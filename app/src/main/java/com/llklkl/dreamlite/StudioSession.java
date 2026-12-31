package com.llklkl.dreamlite;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.TimeUnit;

/** The main thread owns session state, including handoff between activities. */
final class StudioSession {
    private static final long MAX_DECODED_PIXELS = 5_000_000;
    // Only keep a detached session while a foreground task runs or its result awaits return.
    private static StudioSession detached;
    private final Runnable expire = this::expireSession;
    private final Context app;
    private final SharedPreferences settings;
    private final ContentResolver resolver;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ModelStore store;
    final UpdateSession updates;
    private TaskService.Handle task;
    private Thread worker;
    private long progressAt;
    private volatile boolean cancelled;

    Runnable listener, retry;
    final String[] drafts = {"", ""};
    String seedText = "";
    Bitmap source, result;
    String resultInfo, message, error;
    boolean ready, editing, revealResult, showEditor, saved;
    int size = 512;
    int percent;

    StudioSession(Context app) {
        this.app = app;
        settings = app.getSharedPreferences("inference", Context.MODE_PRIVATE);
        resolver = app.getContentResolver();
        store = new ModelStore(app.getFilesDir());
        updates = new UpdateSession(app);
        updates.onDownloadEnded = this::completedInBackground;
        ready = store.isReady();
    }

    static StudioSession obtain(Context app) {
        return detached != null ? detached : new StudioSession(app);
    }

    boolean foreground() { return task != null || updates.downloading(); }

    void attach(Runnable render) {
        if (detached == this) detached = null;
        main.removeCallbacks(expire);
        listener = render;
        render.run();
    }

    void detach() {
        listener = null;
        if (foreground()) detached = this;
    }

    void destroy() {
        if (listener != null || detached == this) return;
        if (foreground()) detached = this;
        else {
            cancel();
            updates.cancel();
        }
    }

    private void completedInBackground() {
        if (detached == this) {
            // Keep the result available in-process without pinning unused bitmaps forever.
            main.postDelayed(expire, TimeUnit.MINUTES.toMillis(30));
        }
    }

    private void expireSession() {
        if (detached == this && !foreground()) {
            detached = null;
            updates.cancel();
        }
    }

    boolean busy() { return worker != null; }
    boolean stopping() { return cancelled; }

    boolean preferGpu() { return settings.getBoolean("preferGpu", true); }

    void setPreferGpu(boolean value) {
        if (busy() || preferGpu() == value) return;
        settings.edit().putBoolean("preferGpu", value).apply();
        notifyListener();
    }

    void download() {
        start(TaskService.Kind.MODEL_DOWNLOAD, "准备下载模型", () -> {
            store.download(this::progress);
            return () -> showEditor = true;
        });
    }

    void install(Uri uri) {
        start(TaskService.Kind.MODEL_IMPORT, "正在读取模型包", () -> {
            try (InputStream stream = resolver.openInputStream(uri)) {
                if (stream == null) throw new IOException("无法打开模型包，请重新选择");
                store.install(stream, this::progress);
            }
            return () -> showEditor = true;
        });
    }

    void importPhoto(Uri uri) {
        start(null, "正在读取照片", () -> {
            Bitmap photo = decodePhoto(uri);
            return () -> {
                source = photo;
                editing = true;
            };
        });
    }

    void generate(String prompt, long seed) {
        Bitmap photo = editing ? source : null;
        int resolution = size;
        boolean preferGpu = preferGpu();
        start(editing ? TaskService.Kind.EDIT : TaskService.Kind.GENERATE, "正在加载 DreamLite2", () -> {
            long begin = SystemClock.elapsedRealtime();
            DreamEngine.Output output = DreamEngine.generate(store.directory(), prompt, photo, resolution,
                    seed, preferGpu, this::progress);
            long seconds = Math.max(1, (SystemClock.elapsedRealtime() - begin) / 1000);
            return () -> {
                // Cancellation can arrive after the worker finishes but before this UI update.
                if (cancelled) return;
                result = output.image;
                saved = false;
                String backend = output.webGpu ? "WebGPU" : preferGpu ? "已回退至 CPU" : "CPU";
                resultInfo = resolution + " × " + resolution + "  ·  种子 " + seed
                        + "  ·  " + seconds + " 秒  ·  " + backend;
                revealResult = true;
            };
        });
    }

    void save() {
        Bitmap image = result;
        start(null, "正在保存到相册", () -> {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME, "Huiguang_" + System.currentTimeMillis() + ".png");
            values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
            values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Huiguang");
            values.put(MediaStore.Images.Media.IS_PENDING, 1);
            Uri target = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (target == null) throw new IOException("无法创建图片，请检查剩余空间");
            boolean success = false;
            try {
                try (OutputStream out = resolver.openOutputStream(target)) {
                    if (out == null || !image.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                        throw new IOException("图片保存失败，请检查剩余空间");
                    }
                }
                checkCancellation();
                values.clear();
                values.put(MediaStore.Images.Media.IS_PENDING, 0);
                success = resolver.update(target, values, null, null) == 1;
                if (!success) throw new IOException("无法将图片写入相册");
            } finally {
                if (!success) resolver.delete(target, null, null);
            }
            return () -> saved = true;
        });
    }

    private Bitmap decodePhoto(Uri uri) throws IOException {
        // ImageDecoder applies EXIF rotation and mirroring before drawing. Keep enough
        // pixels for the largest supported square without decoding large originals.
        Bitmap photo = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri), (decoder, info, src) -> {
            int width = info.getSize().getWidth(), height = info.getSize().getHeight();
            double scale = Math.min(1, Math.min(1024d / Math.min(width, height),
                    Math.sqrt(MAX_DECODED_PIXELS / ((double) width * height))));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setTargetSize(Math.max(1, (int) (width * scale)), Math.max(1, (int) (height * scale)));
        });
        int side = Math.min(photo.getWidth(), photo.getHeight());
        Bitmap square = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(square);
        canvas.drawColor(0xffffffff);
        int left = (photo.getWidth() - side) / 2, top = (photo.getHeight() - side) / 2;
        canvas.drawBitmap(photo, new Rect(left, top, left + side, top + side),
                new Rect(0, 0, side, side), null);
        photo.recycle();
        return square;
    }

    void cancel() {
        if (worker == null || cancelled) return;
        cancelled = true;
        message = "正在停止，请稍候";
        worker.interrupt();
        notifyListener();
    }

    private void checkCancellation() throws InterruptedException {
        if (cancelled || Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }

    private void progress(String text, int value) throws InterruptedException {
        checkCancellation();
        long now = SystemClock.elapsedRealtime();
        // A reset to zero announces that the same job is restarting on CPU.
        if (now - progressAt < 100 && value > 0 && value < 100) return;
        progressAt = now;
        main.post(() -> {
            if (cancelled) return;
            message = text;
            percent = Math.min(100, Math.max(0, value));
            notifyListener();
        });
    }

    private interface Work {
        /** Returns a small state update to apply on the main thread. */
        Runnable run() throws Exception;
    }

    private void start(TaskService.Kind kind, String text, Work work) {
        if (busy() || updates.downloading()) return;
        message = text;
        error = null;
        retry = null;
        percent = 0;
        progressAt = 0;
        worker = new Thread(() -> {
            try {
                checkCancellation();
                Runnable done = work.run();
                main.post(() -> finish(done, null));
            } catch (OutOfMemoryError e) {
                main.post(() -> finish(null, "内存不足。请关闭其他应用并尝试 512 尺寸。"));
            } catch (LinkageError e) {
                main.post(() -> finish(null, "无法加载推理组件。请确认设备支持 64 位 ARM 或 x86。"));
            } catch (Exception e) {
                main.post(() -> {
                    if (!cancelled) retry = () -> start(kind, text, work);
                    finish(null, e.getMessage() != null ? e.getMessage() : "操作未完成，请重试");
                });
            }
        }, "DreamLite-worker");
        if (kind != null) task = TaskService.begin(app, kind, this::cancel);
        try {
            worker.start();
        } catch (OutOfMemoryError e) {
            finish(null, "内存不足，请关闭其他应用后重试。");
            return;
        }
        notifyListener();
    }

    private void finish(Runnable done, String reason) {
        worker = null;
        if (task != null) {
            task.close();
            task = null;
            completedInBackground();
        }
        ready = store.isReady();
        if (done != null) done.run();
        if (!cancelled) error = reason;
        cancelled = false;
        notifyListener();
    }

    private void notifyListener() {
        if (task != null) task.update(message, percent, cancelled);
        if (listener != null) listener.run();
    }
}
