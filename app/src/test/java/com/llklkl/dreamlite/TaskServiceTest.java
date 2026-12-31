package com.llklkl.dreamlite;

import android.Manifest;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.os.PowerManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowPowerManager;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Only the expensive download and inference are faked. Dispatch service intents explicitly. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, shadows = {TaskServiceTest.Store.class, TaskServiceTest.Engine.class})
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
public class TaskServiceTest {
    private static CountDownLatch entered, release;
    private Application app;
    private ActivityController<MainActivity> screen;
    private ServiceController<TaskService> service;
    private StudioSession session;

    @Implements(value = ModelStore.class, isInAndroidSdk = false)
    public static class Store {
        @Implementation protected void download(ModelStore.Progress progress) throws Exception {
            entered.countDown();
            release.await(10, TimeUnit.SECONDS);
        }
    }

    @Implements(value = DreamEngine.class, isInAndroidSdk = false)
    public static class Engine {
        @Implementation protected static Bitmap generate(File dir, String prompt, Bitmap reference,
                int size, long seed, DreamEngine.Progress progress) throws Exception {
            entered.countDown();
            release.await(10, TimeUnit.SECONDS);
            return Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
        }
    }

    @Before public void launch() {
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        app = RuntimeEnvironment.getApplication();
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        session = open();
        assertNull(shadowOf(screen.get()).getLastRequestedPermission());
        assertNull(shadowOf(app).peekNextStartedService());
    }

    private StudioSession open() {
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        ShadowLooper.idleMainLooper();
        return (StudioSession) screen.get().onRetainNonConfigurationInstance();
    }

    @After public void close() {
        release.countDown();
        if (screen != null) screen.close();
        if (service != null) service.destroy();
    }

    private TaskService startService(int type) {
        Intent intent = shadowOf(app).getNextStartedService();
        assertNotNull(intent);
        assertEquals(TaskService.class.getName(), intent.getComponent().getClassName());
        service = Robolectric.buildService(TaskService.class, intent).create().startCommand(0, 1);
        assertEquals(type, service.get().getForegroundServiceType());
        assertTrue(ShadowPowerManager.getLatestWakeLock().isHeld());
        return service.get();
    }

    private void awaitCompletion() throws InterruptedException {
        for (int i = 0; i < 300 && session.busy(); i++) {
            Thread.sleep(10);
            ShadowLooper.idleMainLooper();
        }
        assertFalse(session.busy());
        assertTrue(shadowOf(service.get()).isForegroundStopped());
        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld());
    }

    @Test public void deniedNotificationsDoNotInterruptDownloadOrPromptAgain() throws Exception {
        session.download();
        assertTrue(entered.await(3, TimeUnit.SECONDS));
        TaskService task = startService(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        ShadowActivity.PermissionsRequest request = shadowOf(screen.get()).getLastRequestedPermission();
        assertNotNull(request);
        assertArrayEquals(new String[]{Manifest.permission.POST_NOTIFICATIONS}, request.requestedPermissions);
        screen.get().onRequestPermissionsResult(request.requestCode, request.requestedPermissions,
                new int[]{PackageManager.PERMISSION_DENIED});
        screen.close();
        assertSame(session, open());
        assertTrue(session.busy());
        assertFalse(session.stopping());
        assertNull(shadowOf(screen.get()).getLastRequestedPermission());
        Intent cancel = shadowOf(shadowOf(task).getLastForegroundNotification().actions[0].actionIntent)
                .getSavedIntent();
        task.onStartCommand(cancel, 0, 2);
        assertTrue(session.stopping());
        awaitCompletion();
    }

    @Test public void generationCompletesWithoutActivityAndResultReattaches() throws Exception {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        session.generate("本地提示词", 37);
        assertTrue(entered.await(3, TimeUnit.SECONDS));
        TaskService task = startService(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING);
        Notification status = shadowOf(task).getLastForegroundNotification();
        assertEquals(MainActivity.class.getName(),
                shadowOf(status.contentIntent).getSavedIntent().getComponent().getClassName());
        assertFalse(status.extras.toString().contains("本地提示词"));
        screen.close();
        screen = null;
        assertFalse(session.stopping());
        release.countDown();
        awaitCompletion();
        assertNotNull(session.result);
        assertSame(session.result, open().result);
    }

    @Test public void progressOldCancelAndTimeoutAreScopedToTheirTasks() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        TaskService.Handle first = TaskService.begin(app, TaskService.Kind.MODEL_IMPORT, () -> fail());
        TaskService old = startService(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        int id = shadowOf(old).getLastForegroundNotificationId();
        NotificationManager manager = app.getSystemService(NotificationManager.class);
        first.update("导入模型", 52, false);
        Notification progress = shadowOf(manager).getNotification(id);
        assertEquals(52, progress.extras.getInt(Notification.EXTRA_PROGRESS));
        Intent stale = shadowOf(progress.actions[0].actionIntent).getSavedIntent();
        first.close();
        assertNull(shadowOf(manager).getNotification(id));
        service.destroy();

        int[] calls = {0};
        TaskService.Handle next = TaskService.begin(app, TaskService.Kind.EDIT, () -> calls[0]++);
        TaskService task = startService(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING);
        PowerManager.WakeLock lock = ShadowPowerManager.getLatestWakeLock();
        task.onStartCommand(stale, 0, 2);
        assertEquals(0, calls[0]);
        assertTrue(lock.isHeld());
        task.onTimeout(2, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING);
        assertEquals(1, calls[0]);
        assertTrue(shadowOf(task).isStoppedBySelf());
        assertFalse(lock.isHeld());
        next.close();
    }
}
