package com.llklkl.dreamlite;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.widget.ProgressBar;

import java.io.File;
import java.util.Locale;

/** A user-initiated update. The file manager handles opening the saved APK. */
final class UpdateSession {
    private enum Step {
        IDLE, CHECKING, CURRENT, AVAILABLE, DOWNLOADING, SAVING, READY, MANUAL,
        CHECK_ERROR, DOWNLOAD_ERROR
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Activity activity;
    private AlertDialog dialog;
    private ProgressBar progress;
    private Step step = Step.IDLE;
    private String currentVersion, error;
    private ReleaseClient.Release release;
    private String savedName;
    private int percent;
    private ReleaseClient client;
    private Thread worker;
    private TaskService.Handle notification;
    Runnable onDownloadStarted, onDownloadEnded;

    UpdateSession(Context app) {
        this.app = app;
    }

    boolean downloading() { return step == Step.DOWNLOADING || step == Step.SAVING; }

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
            step = Step.CHECK_ERROR;
            error = "无法读取当前应用版本。";
            render();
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
            try {
                if (download == null) {
                    ReleaseClient.Release found = request.check(version);
                    main.post(() -> finish(request, found, null, null));
                } else {
                    String name = downloadAndSave(request, download);
                    main.post(() -> finish(request, download, name, null));
                }
            } catch (Exception e) {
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

    private String downloadAndSave(ReleaseClient request, ReleaseClient.Release download) throws Exception {
        File target = UpdatePackage.target(app);
        try {
            request.download(download, target, value -> {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                main.post(() -> {
                    if (request != client) return;
                    percent = value;
                    notification.update(percent >= 100 ? "正在校验安装包" : "正在下载绘光 " + download.version,
                            percent, false);
                    displayProgress();
                });
            });
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            UpdatePackage.verify(app, target, download.version);
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            main.post(() -> {
                if (request != client) return;
                step = Step.SAVING;
                notification.update("正在保存到下载目录", 0, false);
                displayProgress();
            });
            return UpdatePackage.save(app, target, download.version);
        } finally {
            // Only the private staging file belongs to this session.
            target.delete();
        }
    }

    private void endDownload() {
        if (notification == null) return;
        notification.close();
        notification = null;
        if (onDownloadEnded != null) onDownloadEnded.run();
    }

    private void finish(ReleaseClient request, ReleaseClient.Release result, String name, String problem) {
        if (request != client) return;
        client = null;
        worker = null;
        if (problem != null) {
            error = problem;
            step = step == Step.CHECKING ? Step.CHECK_ERROR : Step.DOWNLOAD_ERROR;
        } else {
            release = result;
            savedName = name;
            step = name != null ? Step.READY : result != null ? Step.AVAILABLE : Step.CURRENT;
        }
        endDownload();
        render();
    }

    void cancel() {
        if (worker != null) worker.interrupt();
        if (client != null) client.cancel();
        worker = null;
        client = null;
        savedName = null;
        release = null;
        step = Step.IDLE;
        endDownload();
        closeDialog();
    }

    private void openDownloads() {
        if (activity == null || step != Step.READY) return;
        try {
            activity.startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS));
            cancel();
        } catch (ActivityNotFoundException | SecurityException e) {
            step = Step.MANUAL;
            render();
        }
    }

    private void render() {
        closeDialog();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (step == Step.IDLE) return;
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
                                + String.format(Locale.ROOT, "%.1f MB", release.size / 1_000_000d)
                                + "\n校验通过后，安装包会保存到系统「下载」目录。")
                        .setPositiveButton("下载更新", (d, which) -> start(release))
                        .setNegativeButton("暂不更新", (d, which) -> cancel());
                break;
            case DOWNLOADING:
            case SAVING:
                progress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
                int inset = Math.round(24 * activity.getResources().getDisplayMetrics().density);
                progress.setPadding(inset, 0, inset, 0);
                box.setTitle("正在下载更新").setMessage("正在连接 GitHub…").setView(progress)
                        .setNegativeButton("取消", (d, which) -> cancel());
                break;
            case READY:
                box.setTitle("更新包已保存").setMessage("安装包已通过校验。请先保存作品，再到「下载」目录点击以下文件安装更新。\n\n"
                                + savedName)
                        .setPositiveButton("打开下载目录", (d, which) -> openDownloads())
                        .setNegativeButton("稍后", (d, which) -> cancel());
                break;
            case MANUAL:
                box.setTitle("请手动打开下载目录").setMessage("请在文件管理器中打开「下载」目录，点击以下文件安装更新。\n\n"
                                + savedName)
                        .setPositiveButton("知道了", (d, which) -> cancel());
                break;
            case CHECK_ERROR:
            case DOWNLOAD_ERROR:
                box.setTitle(step == Step.CHECK_ERROR ? "检查更新失败" : "下载更新失败")
                        .setMessage(error)
                        .setNegativeButton("返回", (d, which) -> cancel())
                        .setPositiveButton("重试", (d, which) -> {
                            if (step == Step.CHECK_ERROR) check();
                            else if (step == Step.DOWNLOAD_ERROR) start(release);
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
        if (step == Step.SAVING) {
            progress.setIndeterminate(true);
            dialog.setMessage("正在保存到下载目录…");
            return;
        }
        progress.setProgress(percent);
        dialog.setMessage(percent >= 100 ? "正在校验安装包…" : "绘光 " + release.version + " · " + percent + "%");
    }
}
