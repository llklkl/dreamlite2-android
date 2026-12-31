package com.llklkl.dreamlite;

import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Locale;

/** Blocking model installation. Call download and install off the main thread. */
public final class ModelStore {
    public interface Progress {
        void update(String message, int percent) throws InterruptedException;
    }

    private static final String SOURCE = "https://huggingface.co/Tommyksjw82/"
            + "DreamLite2-mobile-android-onnx/resolve/69849c5be0a12639c27c268583a8a4fed799a6c1/"
            + "DreamLite2-android-model-v1.bin";
    private static final long TOTAL = 1_390_271_833L;
    private static final String SHA256 = "8a7da587c4c95395c82dd8d9e7e7351f09a3ad00658ffa8179cacf7eef9c9903";
    private static final String HEADER_SHA256 = "c225b314a8afc723fee7dce1ab403ff9bf7bea6559d89ddd1d354710c7b90d4e";
    // A newly launched activity may overlap a previous activity's cancellation.
    private static final Object INSTALL_LOCK = new Object();

    // The pinned DLPK v1 manifest, in wire order. Never use paths from a network
    // response or user file. The header is retained to verify the whole package.
    private static final class Part {
        final String name;
        final long size;

        Part(String name, long size) {
            this.name = name;
            this.size = size;
        }
    }

    private static final Part[] PARTS = {
            new Part(".dlpk", 2301),
            new Part("prompt.json", 703), new Part("vocab.bin", 2339137),
            new Part("embed.bin", 255272960),
            new Part("text.onnx", 351210), new Part("text.onnx.data", 596205568),
            new Part("down.onnx", 33664), new Part("down.onnx.data", 43868160),
            new Part("mid.onnx", 411472), new Part("mid.onnx.data", 441773056),
            new Part("up.onnx", 39821), new Part("up.onnx.data", 39212544),
            new Part("enc0.onnx", 16166), new Part("enc0.onnx.data", 3551488),
            new Part("enc1.onnx", 10271), new Part("enc1.onnx.data", 1802496),
            new Part("dec0.onnx", 11257), new Part("dec0.onnx.data", 1950208),
            new Part("dec1.onnx", 15575), new Part("dec1.onnx.data", 3403776)
    };

    private final File ready;
    private final File stage;

    public ModelStore(File filesDir) {
        ready = new File(filesDir, "dreamlite2-v1");
        stage = new File(filesDir, "dreamlite2-v1.partial");
    }

    public File directory() {
        return ready;
    }

    /** Only the final atomic rename can create this directory. No network I/O. */
    public boolean isReady() {
        return prefix(ready) == TOTAL;
    }

    // Number of consecutive bytes saved, or -1 for an inconsistent directory.
    private static long prefix(File dir) {
        if (!Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) return -1;
        long bytes = 0;
        boolean ended = false;
        for (Part part : PARTS) {
            File file = new File(dir, part.name);
            if (Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                if (ended || !Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)
                        || file.length() > part.size) return -1;
                bytes += file.length();
            }
            if (file.length() != part.size) ended = true;
        }
        return bytes;
    }

    private static void clear(File dir) throws IOException {
        if (Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            for (Part part : PARTS) Files.deleteIfExists(new File(dir, part.name).toPath());
        }
        Files.deleteIfExists(dir.toPath());
    }

    private void prepare(long offset) throws IOException {
        clear(ready);
        if (offset == 0) clear(stage);
        Files.createDirectories(stage.toPath());
        long required = TOTAL - offset + 64L * 1024 * 1024;
        if (stage.getUsableSpace() < required) {
            throw new IOException("可用空间不足，请至少保留 " + ((required + 999999) / 1000000) + " MB");
        }
    }

    public void download(Progress progress) throws Exception {
        synchronized (INSTALL_LOCK) {
            if (isReady()) return;
            downloadParts(progress);
            verifyAndPublish(progress);
        }
    }

    private void downloadParts(Progress progress) throws Exception {
        for (int attempt = 0; ; attempt++) {
            checkCancelled();
            long offset = Math.max(0, prefix(stage));
            prepare(offset);
            if (offset == TOTAL) break;
            progress.update(offset == 0 ? "正在连接模型仓库" : "正在恢复下载", percent(offset));
            try {
                fetch(offset, progress);
                break;
            } catch (SocketException | SocketTimeoutException | UnknownHostException | EOFException e) {
                checkCancelled();
                if (attempt >= 2) throw new IOException("网络中断，已保留进度，请稍后重试", e);
                progress.update("网络中断，正在重试", percent(Math.max(0, prefix(stage))));
                Thread.sleep(1000L << attempt);
            }
        }
    }

    private void fetch(long offset, Progress progress) throws Exception {
        URL url = new URL(SOURCE);
        for (int hop = 0; hop < 8; hop++) {
            checkCancelled();
            if (!"https".equalsIgnoreCase(url.getProtocol())) throw new IOException("下载链接必须使用 HTTPS");
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            try {
                conn.setInstanceFollowRedirects(false);
                conn.setUseCaches(false);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(20000);
                conn.setRequestProperty("Accept-Encoding", "identity");
                if (offset > 0) conn.setRequestProperty("Range", "bytes=" + offset + "-");
                int status = conn.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = conn.getHeaderField("Location");
                    if (location == null) throw new IOException("下载链接无效");
                    url = new URL(url, location);
                    continue;
                }
                if (status == 206) {
                    String range = "bytes " + offset + "-" + (TOTAL - 1) + "/" + TOTAL;
                    if (!range.equals(conn.getHeaderField("Content-Range"))) {
                        throw new IOException("服务器返回的文件范围有误，请重试");
                    }
                } else if (status == 200) {
                    // A server can ignore Range and return the complete object.
                    offset = 0;
                } else {
                    throw new IOException("模型下载失败（HTTP " + status + "），请重试或导入本地模型包");
                }
                long length = conn.getContentLengthLong();
                if (length >= 0 && length != TOTAL - offset) throw new IOException("模型下载大小不匹配");
                try (InputStream stream = conn.getInputStream()) {
                    receive(stream, offset, "下载", progress);
                }
                return;
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("下载链接重定向过多");
    }

    /** The caller owns input and closes it, including on cancellation. */
    public void install(InputStream input, Progress progress) throws Exception {
        synchronized (INSTALL_LOCK) {
            if (isReady()) return;
            checkCancelled();
            try {
                receive(input, 0, "导入", progress);
            } catch (EOFException e) {
                throw new IOException("模型包不完整，请重新下载或导入", e);
            }
            verifyAndPublish(progress);
        }
    }

    private void receive(InputStream input, long offset, String action, Progress progress) throws Exception {
        byte[] buffer = new byte[256 * 1024];
        if (offset == 0) {
            // Refuse arbitrary files before replacing a partial download.
            byte[] header = new byte[(int) PARTS[0].size];
            new java.io.DataInputStream(input).readFully(header);
            if (!matches(MessageDigest.getInstance("SHA-256").digest(header), HEADER_SHA256)) {
                throw new IOException("请选择 DreamLite2-android-model-v1.bin 原版模型包");
            }
            checkCancelled();
            prepare(0);
            try (FileOutputStream out = new FileOutputStream(new File(stage, PARTS[0].name))) {
                out.write(header);
            }
            offset = header.length;
        }
        long start = 0;
        long nextReport = offset;
        for (Part part : PARTS) {
            long end = start + part.size;
            if (offset < end) {
                try (FileOutputStream out = new FileOutputStream(new File(stage, part.name), offset > start)) {
                    while (offset < end) {
                        checkCancelled();
                        if (offset >= nextReport) {
                            progress.update(action + "模型 " + (offset / 1000000) + " / 1390 MB", percent(offset));
                            nextReport = offset + 4000000;
                        }
                        int n = input.read(buffer, 0, (int) Math.min(buffer.length, end - offset));
                        if (n == -1) throw new EOFException("模型包不完整，请重新下载或导入");
                        out.write(buffer, 0, n);
                        offset += n;
                    }
                }
            }
            start = end;
        }
        if (input.read() != -1) {
            clear(stage);
            throw new IOException("模型包大小不匹配");
        }
    }

    private void verifyAndPublish(Progress progress) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[256 * 1024];
        long bytes = 0;
        int last = -1;
        for (Part part : PARTS) {
            try (FileInputStream in = new FileInputStream(new File(stage, part.name))) {
                int n;
                while ((n = in.read(buffer)) != -1) {
                    checkCancelled();
                    int value = 90 + (int) (bytes * 10 / TOTAL);
                    if (value != last) progress.update("正在校验模型完整性", value);
                    last = value;
                    digest.update(buffer, 0, n);
                    bytes += n;
                }
            }
        }
        if (!matches(digest.digest(), SHA256) || prefix(stage) != TOTAL) {
            clear(stage);
            throw new IOException("模型校验失败，已清理损坏文件，请重新下载");
        }
        checkCancelled();
        Files.move(stage.toPath(), ready.toPath(), StandardCopyOption.ATOMIC_MOVE);
        progress.update("模型已就绪", 100);
    }

    private static int percent(long bytes) {
        return (int) (bytes * 90 / TOTAL);
    }

    private static boolean matches(byte[] digest, String expected) {
        StringBuilder hex = new StringBuilder();
        for (byte b : digest) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
        return expected.contentEquals(hex);
    }

    private static void checkCancelled() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("已取消");
    }
}
