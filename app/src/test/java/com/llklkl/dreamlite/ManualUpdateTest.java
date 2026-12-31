package com.llklkl.dreamlite;

import android.Manifest;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.MediaStore.MediaColumns;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowSigningInfo;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Test the real activity and its system intents, with no DNS or network dependency. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "zh-rCN-w390dp-h844dp-port-xhdpi",
        shadows = {ManualUpdateTest.GitHub.class, ManualUpdateTest.Archive.class})
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
public class ManualUpdateTest {
    private static final String NEXT = "9.0.0";
    private static final String SAVED_NAME = "绘光-v9.0.0 (1).apk";
    private Downloads media;
    private ActivityController<MainActivity> controller;
    private MainActivity activity;
    private static volatile int checks, downloads, verifications;
    private static volatile boolean newer, error, invalidArchive;
    private static volatile File downloadedApk;
    private static CountDownLatch downloading, finishDownload, interrupted;

    @Implements(value = ReleaseClient.class, isInAndroidSdk = false)
    public static class GitHub {
        @Implementation protected ReleaseClient.Release check(String version) throws IOException {
            checks++;
            if (error) throw new IOException("网络不可用");
            return newer ? new ReleaseClient.Release(NEXT, 1024, "https://example.invalid/", null) : null;
        }

        @Implementation protected void download(ReleaseClient.Release release, File file,
                                                ReleaseClient.Progress progress) throws Exception {
            downloads++;
            progress.update(50);
            downloading.countDown();
            try {
                if (!finishDownload.await(5, TimeUnit.SECONDS)) throw new IOException("下载超时");
            } catch (InterruptedException e) {
                interrupted.countDown();
                throw e;
            }
            if (error) throw new IOException("下载中断");
            Files.write(file.toPath(), new byte[invalidArchive ? 512 : 1024]);
            downloadedApk = file;
        }
    }

    // Only archive parsing is stubbed. The app still copies the verified bytes via MediaStore.
    @Implements(value = UpdatePackage.class, isInAndroidSdk = false)
    public static class Archive {
        @Implementation protected static void verify(Context context, File file, String expected)
                throws IOException {
            if (!NEXT.equals(expected) || file.length() != 1024) throw new IOException("下载不完整");
            verifications++;
        }
    }

    /** Fake the system Downloads provider, including a duplicate-name resolution. */
    public static class Downloads extends ContentProvider {
        static final Uri COLLECTION = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        static final Uri ENTRY = Uri.withAppendedPath(COLLECTION, "11");
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Uri collection, published, deleted;
        ContentValues inserted;
        int sizeAtPublication;

        @Override public boolean onCreate() { return true; }

        @Override public Uri insert(Uri uri, ContentValues values) {
            collection = uri;
            inserted = new ContentValues(values);
            return Downloads.ENTRY;
        }

        @Override public int update(Uri uri, ContentValues values, String where, String[] args) {
            if (Integer.valueOf(0).equals(values.getAsInteger(MediaColumns.IS_PENDING))) {
                published = uri;
                sizeAtPublication = bytes.size();
            }
            return 1;
        }

        @Override public int delete(Uri uri, String where, String[] args) {
            deleted = uri;
            return 1;
        }

        @Override public Cursor query(Uri uri, String[] projection, String where, String[] args, String order) {
            MatrixCursor rows = new MatrixCursor(new String[]{MediaColumns.DISPLAY_NAME, MediaColumns.SIZE});
            rows.addRow(new Object[]{SAVED_NAME, bytes.size()});
            return rows;
        }

        @Override public String getType(Uri uri) { return "application/vnd.android.package-archive"; }
    }

    @Before public void launch() {
        checks = downloads = verifications = 0;
        newer = error = invalidArchive = false;
        downloadedApk = null;
        downloading = new CountDownLatch(1);
        finishDownload = new CountDownLatch(1);
        interrupted = new CountDownLatch(1);
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        media = Robolectric.setupContentProvider(Downloads.class, Downloads.ENTRY.getAuthority());
        shadowOf(activity.getContentResolver()).registerOutputStreamSupplier(Downloads.ENTRY, () -> media.bytes);
        shadowOf(activity.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        ShadowLooper.idleMainLooper();
    }

    @After public void close() {
        finishDownload.countDown();
        if (controller != null) controller.close();
    }

    @Test public void onlyChecksOnTapAndDoesNotCheckAgainAfterRecreation() throws Exception {
        controller.pause().resume();
        ShadowLooper.idleMainLooper();
        assertEquals(0, checks);
        checkNow();
        waitFor("已是最新版本");
        assertEquals(1, checks);
        controller.recreate();
        activity = controller.get();
        ShadowLooper.idleMainLooper();
        assertEquals(1, checks);
        assertEquals(0, downloads);
    }

    @Test public void retryRequiresUserActionAndOfferCanBeDeclined() throws Exception {
        newer = error = true;
        checkNow();
        AlertDialog failure = waitFor("检查更新失败");
        error = false;
        assertEquals(1, checks);
        tap(failure, AlertDialog.BUTTON_POSITIVE);
        AlertDialog offer = waitFor("发现新版本");
        assertTrue(shadowOf(offer).getMessage().toString().contains(NEXT));
        assertEquals(2, checks);
        tap(offer, AlertDialog.BUTTON_NEGATIVE);
        assertEquals(0, downloads);
        assertNull(shadowOf(activity).getNextStartedActivity());
    }

    @Test public void cancelDownloadNeverPublishesApk() throws Exception {
        newer = true;
        checkNow();
        AlertDialog offer = waitFor("发现新版本");
        assertNull(shadowOf(activity).peekNextStartedService());
        tap(offer, AlertDialog.BUTTON_POSITIVE);
        assertTrue(downloading.await(3, TimeUnit.SECONDS));
        Intent start = shadowOf(activity).getNextStartedService();
        assertNotNull(start);
        ServiceController<TaskService> service = Robolectric.buildService(TaskService.class, start)
                .create().startCommand(0, 1);
        try {
            assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, service.get().getForegroundServiceType());
            tap(waitFor("正在下载更新"), AlertDialog.BUTTON_NEGATIVE);
            assertTrue(shadowOf(service.get()).isForegroundStopped());
        } finally {
            service.destroy();
        }
        assertTrue(interrupted.await(3, TimeUnit.SECONDS));
        assertNull(shadowOf(activity).getNextStartedActivity());
        assertEquals(0, verifications);
        assertNull(media.inserted);
    }

    @Test public void reopeningDuringDownloadAndChoosingLaterKeepsThePublishedFile() throws Exception {
        newer = true;
        checkNow();
        tap(waitFor("发现新版本"), AlertDialog.BUTTON_POSITIVE);
        assertTrue(downloading.await(3, TimeUnit.SECONDS));
        controller.close();
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        waitFor("正在下载更新");
        finishDownload.countDown();
        AlertDialog ready = waitFor("更新包已保存");
        assertNull(shadowOf(activity).getNextStartedActivity());
        assertEquals(1, checks);
        assertEquals(1, downloads);
        assertEquals(1, verifications);
        assertEquals("稍后", ready.getButton(AlertDialog.BUTTON_NEGATIVE).getText().toString());
        tap(ready, AlertDialog.BUTTON_NEGATIVE);
        assertFalse(downloadedApk.exists());
        assertEquals(Downloads.ENTRY, media.published);
        assertNull(media.deleted);
        assertNull(shadowOf(activity).getNextStartedActivity());
    }

    @Test public void downloadRetryDoesNotTriggerAnotherCheck() throws Exception {
        newer = true;
        finishDownload.countDown();
        checkNow();
        AlertDialog offer = waitFor("发现新版本");
        error = true;
        tap(offer, AlertDialog.BUTTON_POSITIVE);
        AlertDialog failure = waitFor("下载更新失败");
        assertEquals(1, downloads);
        assertEquals(0, verifications);
        error = false;
        tap(failure, AlertDialog.BUTTON_POSITIVE);
        waitFor("更新包已保存");
        assertNull(shadowOf(activity).getNextStartedActivity());
        assertEquals(1, checks);
        assertEquals(2, downloads);
        assertEquals(1, verifications);
    }

    private AlertDialog downloadUpdate() throws Exception {
        newer = true;
        finishDownload.countDown();
        checkNow();
        tap(waitFor("发现新版本"), AlertDialog.BUTTON_POSITIVE);
        return waitFor("更新包已保存");
    }

    @Test public void publishedUpdateOpensOnlyTheDownloadsListOnTap() throws Exception {
        PackageInfo info = activity.getPackageManager().getPackageInfo(activity.getPackageName(),
                PackageManager.GET_PERMISSIONS);
        assertFalse(Arrays.asList(info.requestedPermissions).contains(Manifest.permission.REQUEST_INSTALL_PACKAGES));
        AlertDialog ready = downloadUpdate();
        assertEquals(1, verifications);
        assertEquals(Downloads.COLLECTION, media.collection);
        assertEquals("绘光-v9.0.0.apk", media.inserted.getAsString(MediaColumns.DISPLAY_NAME));
        assertEquals(Environment.DIRECTORY_DOWNLOADS, media.inserted.getAsString(MediaColumns.RELATIVE_PATH));
        assertEquals("application/vnd.android.package-archive", media.inserted.getAsString(MediaColumns.MIME_TYPE));
        assertEquals(Integer.valueOf(1), media.inserted.getAsInteger(MediaColumns.IS_PENDING));
        assertEquals(Downloads.ENTRY, media.published);
        assertEquals(1024, media.sizeAtPublication);
        assertTrue(shadowOf(ready).getMessage().toString().contains(SAVED_NAME));
        assertFalse(downloadedApk.exists());
        assertNull(shadowOf(activity).getNextStartedActivity());
        assertEquals("打开下载目录", ready.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
        tap(ready, AlertDialog.BUTTON_POSITIVE);
        Intent open = shadowOf(activity).getNextStartedActivity();
        assertEquals(DownloadManager.ACTION_VIEW_DOWNLOADS, open.getAction());
        assertNull(open.getData());
        assertNull(open.getType());
        assertNull(shadowOf(activity).getNextStartedActivity());
        assertNull(media.deleted);
    }

    @Test public void missingDownloadsActivityShowsManualInstructions() throws Exception {
        AlertDialog ready = downloadUpdate();
        shadowOf(activity.getApplication()).checkActivities(true);
        try {
            tap(ready, AlertDialog.BUTTON_POSITIVE);
            AlertDialog fallback = waitFor("请手动打开下载目录");
            assertTrue(shadowOf(fallback).getMessage().toString().contains(SAVED_NAME));
            tap(fallback, AlertDialog.BUTTON_POSITIVE);
            assertNull(media.deleted);
        } finally {
            shadowOf(activity.getApplication()).checkActivities(false);
        }
    }

    @Test public void rejectedApkNeverReachesPublicDownloads() throws Exception {
        newer = invalidArchive = true;
        finishDownload.countDown();
        checkNow();
        tap(waitFor("发现新版本"), AlertDialog.BUTTON_POSITIVE);
        waitFor("下载更新失败");
        assertNull(media.inserted);
        assertFalse(downloadedApk.exists());
    }

    @Test public void failedCopyDeletesOnlyPendingEntry() throws Exception {
        shadowOf(activity.getContentResolver()).registerOutputStreamSupplier(Downloads.ENTRY, () -> new OutputStream() {
            @Override public void write(int b) throws IOException { throw new IOException("磁盘已满"); }
        });
        newer = true;
        finishDownload.countDown();
        checkNow();
        tap(waitFor("发现新版本"), AlertDialog.BUTTON_POSITIVE);
        waitFor("下载更新失败");
        assertEquals(Downloads.ENTRY, media.deleted);
        assertNull(media.published);
        assertFalse(downloadedApk.exists());
        assertNull(shadowOf(activity).getNextStartedActivity());
    }

    @Test public void interruptionDuringCopyDoesNotPublishPartialApk() throws Exception {
        File apk = UpdatePackage.target(activity);
        Files.write(apk.toPath(), new byte[1024]);
        shadowOf(activity.getContentResolver()).registerOutputStreamSupplier(Downloads.ENTRY, () -> new ByteArrayOutputStream() {
            @Override public void write(byte[] b, int off, int len) { Thread.currentThread().interrupt(); }
        });
        try {
            assertThrows(InterruptedException.class, () -> UpdatePackage.save(activity, apk, NEXT));
        } finally {
            Thread.interrupted();
            Files.deleteIfExists(apk.toPath());
        }
        assertEquals(Downloads.ENTRY, media.deleted);
        assertNull(media.published);
    }

    @Test public void rejectsWrongPackageVersionAndSigner() throws Exception {
        PackageInfo installed = apk(1, "1.0", "aa");
        PackageInfo update = apk(2, NEXT, "aa");
        UpdatePackage.verifyMetadata(installed, update, NEXT);
        assertThrows(IOException.class, () -> UpdatePackage.verifyMetadata(installed, update, "3.0"));
        assertThrows(IOException.class, () -> UpdatePackage.verifyMetadata(installed, apk(1, NEXT, "aa"), NEXT));
        assertThrows(IOException.class, () -> UpdatePackage.verifyMetadata(installed, apk(2, NEXT, "bb"), NEXT));
        update.packageName = "another.package";
        assertThrows(IOException.class, () -> UpdatePackage.verifyMetadata(installed, update, NEXT));
    }

    private PackageInfo apk(int code, String name, String signature) {
        PackageInfo info = new PackageInfo();
        info.packageName = activity.getPackageName();
        info.setLongVersionCode(code);
        info.versionName = name;
        info.signingInfo = new SigningInfo();
        ShadowSigningInfo signing = Shadow.extract(info.signingInfo);
        signing.setSignatures(new Signature[]{new Signature(signature)});
        return info;
    }

    private void checkNow() {
        ArrayList<android.view.View> views = new ArrayList<>();
        activity.findViewById(android.R.id.content).findViewsWithText(views, "检查更新",
                android.view.View.FIND_VIEWS_WITH_TEXT);
        assertEquals(1, views.size());
        assertTrue(views.get(0).performClick());
        ShadowLooper.idleMainLooper();
    }

    private AlertDialog waitFor(String title) throws InterruptedException {
        CharSequence current = null;
        for (int i = 0; i < 300; i++) {
            ShadowLooper.idleMainLooper();
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            if (dialog != null && dialog.isShowing()) {
                current = shadowOf(dialog).getTitle();
                if (title.equals(current)) return dialog;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("Expected " + title + ", last dialog was " + current);
    }

    private void tap(AlertDialog dialog, int which) {
        assertTrue(dialog.getButton(which).performClick());
        ShadowLooper.idleMainLooper();
    }
}
