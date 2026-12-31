package com.llklkl.dreamlite;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.widget.Toast;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Foreground lifetime for one user-initiated worker. All transitions are on the main thread. */
public final class TaskService extends Service {
    private static final int NOTIFICATION = 42;
    private static final String CHANNEL = "tasks";
    private static final String CANCEL = "com.llklkl.dreamlite.CANCEL";
    private static Handle active;

    enum Kind {
        MODEL_DOWNLOAD("下载模型"), MODEL_IMPORT("导入模型"), GENERATE("生成图片"),
        EDIT("编辑图片"), APK_DOWNLOAD("下载应用更新");

        final String title;
        Kind(String title) { this.title = title; }

        int type() {
            if (Build.VERSION.SDK_INT >= 35 && (this == GENERATE || this == EDIT)) {
                return ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING;
            }
            return ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;
        }
    }

    static Handle begin(Context app, Kind kind, Runnable cancel) {
        Handle task = new Handle(kind, cancel);
        if (active == null) {
            active = task;
            try {
                Intent intent = new Intent(app, TaskService.class).putExtra("type", kind.type());
                if (app.startForegroundService(intent) != null) return task;
            } catch (IllegalStateException | SecurityException ignored) {
                // Background launches and vendor policies can reject a foreground service.
            }
            active = null;
        }
        warn(app);
        return task;
    }

    private static void warn(Context app) {
        Toast.makeText(app, "无法启用后台任务，请保持绘光在前台运行。", Toast.LENGTH_LONG).show();
    }

    static final class Handle {
        private final Kind kind;
        private final Runnable cancel;
        private final Uri token = Uri.parse("dreamlite:task/" + UUID.randomUUID());
        private TaskService service;
        private String message = "正在准备";
        private int percent;
        private boolean stopping;

        private Handle(Kind kind, Runnable cancel) {
            this.kind = kind;
            this.cancel = cancel;
        }

        /** Only pass the app's progress labels, never prompts, file names or error details. */
        void update(String label, int value, boolean stopping) {
            if (active != this || this.stopping) return;
            boolean immediate = stopping || (percent == 0 && value > 0) || value == 100;
            this.stopping = stopping;
            message = stopping ? "正在停止，请稍候" : label;
            percent = stopping ? 0 : Math.max(0, Math.min(100, value));
            if (service != null) service.schedule(immediate);
        }

        private void requestCancel() {
            if (active != this || stopping) return;
            update(null, 0, true);
            cancel.run();
        }

        void close() {
            if (active != this) return;
            active = null;
            if (service != null) {
                service.release();
                service.stopForeground(STOP_FOREGROUND_REMOVE);
                service.stopSelf();
                service = null;
            }
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock wakeLock;
    private long lastPost;
    private final Runnable refresh = () -> {
        if (active == null || active.service != this) return;
        lastPost = SystemClock.uptimeMillis();
        try {
            getSystemService(NotificationManager.class).notify(NOTIFICATION, notification(active));
        } catch (SecurityException ignored) {
            // Revoking notifications does not revoke the foreground service.
        }
    };

    private void schedule(boolean immediate) {
        main.removeCallbacks(refresh);
        long due = lastPost + 1000;
        if (immediate || SystemClock.uptimeMillis() >= due) refresh.run();
        else main.postAtTime(refresh, due);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        Handle task = active;
        if (intent == null || CANCEL.equals(intent.getAction())) {
            if (task == null) stopSelfResult(startId);
            else if (intent != null && task.token.equals(intent.getData())) task.requestCancel();
            return START_NOT_STICKY;
        }

        try {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel(CHANNEL, "下载与创作进度", NotificationManager.IMPORTANCE_LOW));
            // Even if work finished before Android delivered the start, meet the promotion deadline.
            int type = task != null ? task.kind.type()
                    : intent.getIntExtra("type", ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            startForeground(NOTIFICATION, notification(task), type);
        } catch (IllegalStateException | SecurityException | IllegalArgumentException denied) {
            if (task != null) {
                task.close();
                warn(this);
            }
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        if (task == null) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        task.service = this;
        lastPost = SystemClock.uptimeMillis();
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager.class).newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK, "Huiguang:task");
            wakeLock.setReferenceCounted(false);
            try {
                wakeLock.acquire(TimeUnit.HOURS.toMillis(1));
            } catch (SecurityException ignored) {
                // Continue as a foreground service even if the device disallows the CPU lock.
            }
        }
        return START_NOT_STICKY;
    }

    private Notification notification(Handle task) {
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_task)
                .setColor(getColor(R.color.pine))
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setOngoing(true).setOnlyAlertOnce(true).setLocalOnly(true).setShowWhen(false)
                .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE));
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        if (task == null) return builder.setContentTitle("任务已结束").build();
        if (!task.stopping) {
            Intent cancel = new Intent(this, TaskService.class).setAction(CANCEL).setData(task.token);
            PendingIntent action = PendingIntent.getService(this, 0, cancel, PendingIntent.FLAG_IMMUTABLE);
            builder.addAction(new Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    "取消", action).build());
        }
        return builder.setContentTitle(task.kind.title)
                .setContentText(task.message + (task.percent > 0 ? "  " + task.percent + "%" : ""))
                .setProgress(100, task.percent, task.percent == 0).build();
    }

    private void release() {
        main.removeCallbacks(refresh);
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        wakeLock = null;
    }

    @Override public void onTimeout(int startId, int type) {
        Handle task = active;
        if (task != null && task.service == this) {
            task.requestCancel();
            task.close();
        }
        stopSelf();
    }

    @Override public void onDestroy() {
        release();
        Handle task = active;
        if (task != null && task.service == this) {
            task.service = null;
            task.requestCancel();
            task.close();
        }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
