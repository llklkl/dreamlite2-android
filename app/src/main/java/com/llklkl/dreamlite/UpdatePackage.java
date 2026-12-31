package com.llklkl.dreamlite;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.MediaStore.Downloads;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Keep unverified data private. Only publish a complete, verified APK in Downloads. */
final class UpdatePackage {
    private UpdatePackage() {}

    static File target(Context context) throws IOException {
        File dir = new File(context.getCacheDir(), "updates");
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("无法创建更新缓存，请检查可用空间");
        }
        // Reclaim private files left by a previous process, never public downloads.
        long stale = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1);
        File[] entries = dir.listFiles();
        if (entries != null) {
            for (File entry : entries) {
                if (entry.getName().endsWith(".apk") && entry.lastModified() < stale) {
                    entry.delete();
                }
            }
        }
        return new File(dir, UUID.randomUUID() + ".apk");
    }

    static void verify(Context context, File file, String expectedVersion) throws IOException {
        PackageManager pm = context.getPackageManager();
        try {
            PackageInfo installed = pm.getPackageInfo(context.getPackageName(),
                    PackageManager.GET_SIGNING_CERTIFICATES);
            PackageInfo update = pm.getPackageArchiveInfo(file.getAbsolutePath(),
                    PackageManager.GET_SIGNING_CERTIFICATES);
            verifyMetadata(installed, update, expectedVersion);
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            throw new IOException("无法验证安装包，请重新下载", e);
        }
    }

    static void verifyMetadata(PackageInfo installed, PackageInfo update, String expectedVersion)
            throws IOException {
        if (update == null || !installed.packageName.equals(update.packageName)) {
            throw new IOException("安装包无效或与当前应用不匹配");
        }
        if (update.getLongVersionCode() <= installed.getLongVersionCode()) {
            throw new IOException("安装包的版本号未高于当前版本，已停止保存");
        }
        if (expectedVersion == null || !expectedVersion.equals(update.versionName)) {
            throw new IOException("安装包版本与发布版本不一致");
        }
        Signature current = signer(installed);
        if (current == null || !current.equals(signer(update))) {
            throw new IOException("安装包签名与当前应用不一致，已停止保存");
        }
    }

    private static Signature signer(PackageInfo info) {
        if (info.signingInfo == null) return null;
        Signature[] signers = info.signingInfo.getApkContentsSigners();
        return signers != null && signers.length == 1 ? signers[0] : null;
    }

    static String save(Context app, File verified, String version) throws IOException, InterruptedException {
        checkCancelled();
        long size = verified.length();
        if (size <= 0) throw new IOException("安装包不存在或为空，请重新下载");
        File volume = app.getExternalFilesDir(null);
        long space = volume == null ? 0 : volume.getUsableSpace();
        if (space > 0 && space < size) throw new IOException("存储空间不足，无法保存更新包");

        ContentResolver resolver = app.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(Downloads.DISPLAY_NAME, "绘光-v" + version + ".apk");
        values.put(Downloads.MIME_TYPE, "application/vnd.android.package-archive");
        values.put(Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        values.put(Downloads.IS_PENDING, 1);
        Uri item = null;
        try {
            // Insert a new row even if a file with this version already exists.
            item = resolver.insert(Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
            if (item == null) throw new IOException("无法在下载目录创建安装包");
            try (FileInputStream in = new FileInputStream(verified);
                 OutputStream out = resolver.openOutputStream(item)) {
                if (out == null) throw new IOException("无法写入下载目录");
                byte[] buffer = new byte[64 * 1024];
                long written = 0;
                int n;
                while ((n = in.read(buffer)) != -1) {
                    checkCancelled();
                    out.write(buffer, 0, n);
                    written += n;
                }
                if (written != size) throw new IOException("安装包不完整，请重新下载");
            }
            checkCancelled();
            values.clear();
            values.put(Downloads.IS_PENDING, 0);
            if (resolver.update(item, values, null, null) != 1) throw new IOException("无法发布安装包");
        } catch (IOException | RuntimeException | InterruptedException failure) {
            if (item != null) {
                try {
                    resolver.delete(item, null, null);
                } catch (RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            if (failure instanceof InterruptedException) throw (InterruptedException) failure;
            throw new IOException("无法保存安装包到「下载」目录，请检查可用空间后重试。", failure);
        }

        // MediaStore resolves collisions when publishing. Never guess a conflicting file name.
        try (Cursor cursor = resolver.query(item, new String[]{Downloads.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null && !name.isEmpty()) return name;
            }
        } catch (RuntimeException ignored) {
            // The file was already published. Retrying here would create a duplicate.
        }
        return "最新下载的绘光 v" + version + " 安装包";
    }

    private static void checkCancelled() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }
}
