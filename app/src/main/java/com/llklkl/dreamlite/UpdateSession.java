package com.llklkl.dreamlite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.widget.ProgressBar;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.Locale;

/** A single user-initiated update. Only a resumed Activity can display UI or launch installation. */
final class UpdateSession {
    static final int INSTALL_SETTINGS = 12;
    private enum Step {
        IDLE, CHECKING, CURRENT, AVAILABLE, DOWNLOADING, READY, SETTINGS, RETURNED,
        CHECK_ERROR, DOWNLOAD_ERROR, INSTALL_ERROR
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Activity activity;
    private AlertDialog dialog;
    private ProgressBar progress;
    private Step step = Step.IDLE;
    private String currentVersion, error;
    private ReleaseClient.Release release;
    private File apk;
    private int percent;
    private ReleaseClient client;
    private Thread worker;
    private TaskService.Handle notification;
    Runnable onDownloadStarted, onDownloadEnded;

    UpdateSession(Context app) {
        this.app = app;
    }

    boolean downloading() { return step == Step.DOWNLOADING; }

    void attach(Activity host) {
        activity = host;
        render();
    }

    void detach() {
        closeDialog();
        activity = null;
    }

    private void closeDialog() {
        if (dialog != null) dialog.dismiss();
        dialog = null;
        progress = null;
    }

    // Called only by the header button or an explicit retry.
    void check() {
        if (step != Step.IDLE && step != Step.CHECK_ERROR) return;
        try {
            currentVersion = app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            fail(Step.CHECK_ERROR, "无法读取当前应用版本。");
            return;
        }
        start(null);
    }

    private void start(ReleaseClient.Release download) {
        if (client != null) return;
        ReleaseClient request = new ReleaseClient();
        client = request;
        percent = 0;
        step = download == null ? Step.CHECKING : Step.DOWNLOADING;
        render();
        String version = currentVersion;
        worker = new Thread(() -> {
            File target = null;
            try {
                if (download == null) {
                    ReleaseClient.Release found = request.check(version);
                    main.post(() -> finish(request, found, null, null));
                } else {
                    target = UpdateInstaller.target(app);
                    request.download(download, target, value -> {
                        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                        main.post(() -> {
                            if (request == client) {
                                percent = value;
                                notification.update(percent >= 100 ? "正在校验安装包" : "正在下载绘光 " + download.version,
                                        percent, false);
                                displayProgress();
                            }
                        });
                    });
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    UpdateInstaller.verify(app, target, download.version);
                    File verified = target;
                    main.post(() -> finish(request, download, verified, null));
                }
            } catch (Exception e) {
                if (target != null) target.delete();
                String message = e.getMessage();
                main.post(() -> finish(request, download, null,
                        message == null ? "请稍后重试。" : message));
            }
        }, "Huiguang-update");
        worker.start();
        // A version check never needs a foreground service or notification permission.
        if (download != null) {
            notification = TaskService.begin(app, TaskService.Kind.APK_DOWNLOAD, () -> {
                if (request == client) cancel();
            });
            if (onDownloadStarted != null) onDownloadStarted.run();
        }
    }

    private void endDownload() {
        if (notification == null) return;
        notification.close();
        notification = null;
        if (onDownloadEnded != null) onDownloadEnded.run();
    }

    private void finish(ReleaseClient request, ReleaseClient.Release result, File verified, String problem) {
        // A cancelled request must not affect a subsequent check or leave a verified APK behind.
        if (request != client) {
            if (verified != null) verified.delete();
            return;
        }
        client = null;
        worker = null;
        if (problem != null) {
            error = problem;
            step = step == Step.CHECKING ? Step.CHECK_ERROR : Step.DOWNLOAD_ERROR;
        } else {
            release = result;
            apk = verified;
            step = verified != null ? Step.READY : result != null ? Step.AVAILABLE : Step.CURRENT;
        }
        endDownload();
        render();
    }

    void cancel() {
        if (worker != null) worker.interrupt();
        if (client != null) client.cancel();
        worker = null;
        client = null;
        if (apk != null) apk.delete();
        apk = null;
        release = null;
        step = Step.IDLE;
        endDownload();
        closeDialog();
    }

    void settingsReturned() {
        if (step != Step.SETTINGS) return;
        step = Step.RETURNED;
        render();
    }

    private void install(boolean fromSettings) {
        if (activity == null || apk == null) return;
        try {
            if (UpdateInstaller.allowed(activity)) {
                UpdateInstaller.install(activity, apk);
                apk = null; // The system installer may still be reading the file.
                cancel();
            } else if (fromSettings) {
                fail(Step.INSTALL_ERROR, "尚未授权绘光安装应用。请在系统设置中允许此来源。");
            } else {
                step = Step.SETTINGS;
                closeDialog();
                UpdateInstaller.openSettings(activity, INSTALL_SETTINGS);
            }
        } catch (FileNotFoundException e) {
            apk = null;
            fail(Step.DOWNLOAD_ERROR, "安装包已被清理，请点击重试重新下载。");
        } catch (Exception e) {
            fail(Step.INSTALL_ERROR, "无法打开系统安装程序。请检查安装权限和设备限制。");
        }
    }

    private void fail(Step reason, String message) {
        error = message;
        step = reason;
        render();
    }

    private void render() {
        closeDialog();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (step == Step.IDLE || step == Step.SETTINGS) return;
        if (step == Step.RETURNED) {
            install(true);
            return;
        }
        AlertDialog.Builder box = new AlertDialog.Builder(activity)
                .setOnCancelListener(d -> cancel());
        String current = "当前版本 " + currentVersion;
        switch (step) {
            case CHECKING:
                box.setTitle("正在检查更新").setMessage(current + "\n正在连接 GitHub…")
                        .setNegativeButton("取消", (d, which) -> cancel());
                break;
            case CURRENT:
                box.setTitle("已是最新版本").setMessage(current)
                        .setPositiveButton("知道了", (d, which) -> cancel());
                break;
            case AVAILABLE:
                box.setTitle("发现新版本")
                        .setMessage(current + "\n最新版本 " + release.version + "\n安装包 "
                                + String.format(Locale.ROOT, "%.1f MB", release.size / 1_000_000d))
                        .setPositiveButton("下载更新", (d, which) -> start(release))
                        .setNegativeButton("暂不更新", (d, which) -> cancel());
                break;
            case DOWNLOADING:
                progress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
                int inset = Math.round(24 * activity.getResources().getDisplayMetrics().density);
                progress.setPadding(inset, 0, inset, 0);
                box.setTitle("正在下载更新").setMessage("正在连接 GitHub…").setView(progress)
                        .setNegativeButton("取消", (d, which) -> cancel());
                break;
            case READY:
                box.setTitle("安装更新").setMessage("绘光 " + release.version
                                + " 已通过校验。请先保存作品，再按系统提示确认安装。如需授权，请允许绘光安装应用。")
                        .setPositiveButton("立即安装", (d, which) -> install(false))
                        .setNegativeButton("取消", (d, which) -> cancel());
                break;
            case CHECK_ERROR:
            case DOWNLOAD_ERROR:
            case INSTALL_ERROR:
                box.setTitle(step == Step.CHECK_ERROR ? "检查更新失败"
                                : step == Step.DOWNLOAD_ERROR ? "下载更新失败" : "安装更新失败")
                        .setMessage(error)
                        .setNegativeButton("返回", (d, which) -> cancel())
                        .setPositiveButton("重试", (d, which) -> {
                            if (step == Step.CHECK_ERROR) check();
                            else if (step == Step.DOWNLOAD_ERROR) start(release);
                            else install(false);
                        });
                break;
            default:
                return;
        }
        dialog = box.show();
        displayProgress();
    }

    private void displayProgress() {
        if (progress == null || dialog == null) return;
        progress.setProgress(percent);
        dialog.setMessage(percent >= 100 ? "正在校验安装包…" : "绘光 " + release.version + " · " + percent + "%");
    }
}
