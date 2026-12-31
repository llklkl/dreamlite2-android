package com.llklkl.dreamlite;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.provider.Settings;

import java.io.File;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Checks a downloaded APK before handing it to the system installer. */
final class UpdateInstaller {
    private UpdateInstaller() {}

    static File target(Context context) throws IOException {
        File dir = UpdateProvider.directory(context);
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("无法创建更新缓存，请检查可用空间");
        }
        // The installer can read asynchronously after we return to our activity.
        // Reclaim old files only on a subsequent user-requested download.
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
            throw new IOException("安装包的版本号未高于当前版本，已停止安装");
        }
        if (expectedVersion == null || !expectedVersion.equals(update.versionName)) {
            throw new IOException("安装包版本与发布版本不一致");
        }
        Signature current = signer(installed);
        if (current == null || !current.equals(signer(update))) {
            throw new IOException("安装包签名与当前应用不一致，已停止安装");
        }
    }

    private static Signature signer(PackageInfo info) {
        if (info.signingInfo == null) return null;
        Signature[] signers = info.signingInfo.getApkContentsSigners();
        return signers != null && signers.length == 1 ? signers[0] : null;
    }

    static boolean allowed(Context context) {
        return context.getPackageManager().canRequestPackageInstalls();
    }

    static void openSettings(Activity activity, int requestCode) {
        Uri app = Uri.fromParts("package", activity.getPackageName(), null);
        activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, app),
                requestCode);
    }

    static void install(Activity activity, File file) throws IOException {
        Uri uri = UpdateProvider.uriFor(activity, file);
        activity.startActivity(new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, UpdateProvider.APK_TYPE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
    }
}
