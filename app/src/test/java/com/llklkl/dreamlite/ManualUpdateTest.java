package com.llklkl.dreamlite;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.provider.Settings;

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
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowSigningInfo;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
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
    private static final String AUTHORITY = "com.llklkl.dreamlite.updates";
    private ActivityController<MainActivity> controller;
    private MainActivity activity;
    private static volatile int checks, downloads, verifications;
    private static volatile boolean newer, error;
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
            Files.write(file.toPath(), new byte[1024]);
            downloadedApk = file;
        }
    }

    // Stub only APK parsing for the fake download. The settings, provider and install
    // intent use the production methods. Signature comparisons are tested separately.
    @Implements(value = UpdateInstaller.class, isInAndroidSdk = false)
    public static class Archive {
        @Implementation protected static void verify(Context context, File file, String expected)
                throws IOException {
            if (!NEXT.equals(expected) || file.length() != 1024) throw new IOException("下载不完整");
            verifications++;
        }
    }

    @Before public void launch() {
        checks = downloads = verifications = 0;
        newer = error = false;
        downloadedApk = null;
        downloading = new CountDownLatch(1);
        finishDownload = new CountDownLatch(1);
        interrupted = new CountDownLatch(1);
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        // Keep installer intents distinct from the system notification prompt tested by TaskServiceTest.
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

    @Test public void cancelDownloadNeverStartsInstaller() throws Exception {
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
    }

    @Test public void reopeningDuringDownloadStillRequiresExplicitInstallation() throws Exception {
        newer = true;
        shadowOf(activity.getPackageManager()).setCanRequestPackageInstalls(true);
        checkNow();
        tap(waitFor("发现新版本"), AlertDialog.BUTTON_POSITIVE);
        assertTrue(downloading.await(3, TimeUnit.SECONDS));
        controller.close();
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        waitFor("正在下载更新");
        finishDownload.countDown();
        AlertDialog ready = waitFor("安装更新");
        assertNull(shadowOf(activity).getNextStartedActivity());
        assertEquals(1, checks);
        assertEquals(1, downloads);
        assertEquals(1, verifications);
        tap(ready, AlertDialog.BUTTON_NEGATIVE);
        assertFalse(downloadedApk.exists());
    }

    @Test public void downloadRetryAndPermissionDenialDoNotTriggerAnotherCheck() throws Exception {
        newer = true;
        finishDownload.countDown();
        shadowOf(activity.getPackageManager()).setCanRequestPackageInstalls(false);
        checkNow();
        AlertDialog offer = waitFor("发现新版本");
        error = true;
        tap(offer, AlertDialog.BUTTON_POSITIVE);
        AlertDialog failure = waitFor("下载更新失败");
        assertEquals(1, downloads);
        assertEquals(0, verifications);
        error = false;
        tap(failure, AlertDialog.BUTTON_POSITIVE);
        tap(waitFor("安装更新"), AlertDialog.BUTTON_POSITIVE);
        ShadowActivity.IntentForResult settings = shadowOf(activity).getNextStartedActivityForResult();
        shadowOf(activity).getNextStartedActivity(); // Consume the settings intent.
        activity.onActivityResult(settings.requestCode, Activity.RESULT_CANCELED, null);
        tap(waitFor("安装更新失败"), AlertDialog.BUTTON_NEGATIVE);
        assertNull(shadowOf(activity).getNextStartedActivity());
        assertEquals(1, checks);
        assertEquals(2, downloads);
        assertEquals(1, verifications);
    }

    @Test public void missingApkAfterPermissionRequiresExplicitDownloadRetry() throws Exception {
        newer = true;
        finishDownload.countDown();
        shadowOf(activity.getPackageManager()).setCanRequestPackageInstalls(false);
        checkNow();
        tap(waitFor("发现新版本"), AlertDialog.BUTTON_POSITIVE);
        tap(waitFor("安装更新"), AlertDialog.BUTTON_POSITIVE);
        ShadowActivity.IntentForResult settings = shadowOf(activity).getNextStartedActivityForResult();
        shadowOf(activity).getNextStartedActivity(); // Consume the settings intent.
        Files.delete(downloadedApk.toPath());
        shadowOf(activity.getPackageManager()).setCanRequestPackageInstalls(true);
        activity.onActivityResult(settings.requestCode, Activity.RESULT_OK, null);
        AlertDialog failure = waitFor("下载更新失败");
        assertNull(shadowOf(activity).getNextStartedActivity());
        assertEquals(1, downloads);
        assertEquals("重试", failure.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
        tap(failure, AlertDialog.BUTTON_POSITIVE);
        waitFor("安装更新");
        assertEquals(1, checks);
        assertEquals(2, downloads);
        assertEquals(2, verifications);
        assertTrue(downloadedApk.isFile());
    }

    @Test public void permissionReturnLaunchesInstallerWithReadOnlyUri() throws Exception {
        newer = true;
        finishDownload.countDown();
        shadowOf(activity.getPackageManager()).setCanRequestPackageInstalls(false);
        checkNow();
        tap(waitFor("发现新版本"), AlertDialog.BUTTON_POSITIVE);
        AlertDialog ready = waitFor("安装更新");
        assertEquals(1, verifications);
        assertNull(shadowOf(activity).getNextStartedActivity());
        tap(ready, AlertDialog.BUTTON_POSITIVE);
        ShadowActivity.IntentForResult settings = shadowOf(activity).getNextStartedActivityForResult();
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, settings.intent.getAction());
        assertEquals("package:" + activity.getPackageName(), settings.intent.getDataString());
        shadowOf(activity.getPackageManager()).setCanRequestPackageInstalls(true);
        activity.onActivityResult(settings.requestCode, Activity.RESULT_OK, null);
        ShadowLooper.idleMainLooper();
        Intent install = shadowOf(activity).getNextStartedActivity();
        assertEquals(Intent.ACTION_VIEW, install.getAction());
        assertEquals("application/vnd.android.package-archive", install.getType());
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,
                install.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
        assertEquals("content", install.getScheme());
        assertEquals(AUTHORITY, install.getData().getAuthority());
        assertEquals(1, checks);
        assertEquals(1, downloads);
    }

    @Test public void providerServesOnlyOneReadOnlyApkUri() throws Exception {
        ProviderInfo info = activity.getPackageManager().resolveContentProvider(AUTHORITY, 0);
        assertNotNull(info);
        assertFalse(info.exported);
        assertTrue(info.grantUriPermissions);
        UpdateProvider provider = Robolectric.setupContentProvider(UpdateProvider.class, AUTHORITY);
        File file = UpdateInstaller.target(activity);
        Files.write(file.toPath(), new byte[]{42});
        Uri uri = UpdateProvider.uriFor(activity, file);
        try (Cursor apk = provider.query(uri, null, null, null, null)) {
            assertTrue(apk.moveToFirst());
            assertEquals(1L, apk.getLong(apk.getColumnIndexOrThrow(OpenableColumns.SIZE)));
        }
        assertThrows(FileNotFoundException.class, () -> provider.openFile(uri, "rw"));
        assertThrows(FileNotFoundException.class, () -> provider.openFile(Uri.parse(
                "content://" + AUTHORITY + "/../" + file.getName()), "r"));
    }

    @Test public void rejectsWrongPackageVersionAndSigner() throws Exception {
        PackageInfo installed = apk(1, "1.0", "aa");
        PackageInfo update = apk(2, NEXT, "aa");
        UpdateInstaller.verifyMetadata(installed, update, NEXT);
        assertThrows(IOException.class, () -> UpdateInstaller.verifyMetadata(installed, update, "3.0"));
        assertThrows(IOException.class, () -> UpdateInstaller.verifyMetadata(installed, apk(1, NEXT, "aa"), NEXT));
        assertThrows(IOException.class, () -> UpdateInstaller.verifyMetadata(installed, apk(2, NEXT, "bb"), NEXT));
        update.packageName = "another.package";
        assertThrows(IOException.class, () -> UpdateInstaller.verifyMetadata(installed, update, NEXT));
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
