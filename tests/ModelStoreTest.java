package com.llklkl.dreamlite;

import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLStreamHandler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * JDK 11+, no network or Android dependency. Pass the original model file as
 * the only argument. A partial file (>=16 KiB) exercises all failure cases.
 */
public final class ModelStoreTest {
    private static final long TOTAL = 1_390_271_833L;
    private static final int PREFIX = 16 * 1024;
    private static final ModelStore.Progress SILENT = (message, percent) -> {};
    private static Path packageFile;
    private static int requests;
    private static int status;
    private static long expectedOffset;
    private static boolean wrongRange;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private interface Action {
        void run() throws Exception;
    }

    private static void expectError(Action action, String message) throws Exception {
        try {
            action.run();
            throw new AssertionError("Expected failure: " + message);
        } catch (IOException e) {
            check(e.getMessage().contains(message), e.toString());
        }
    }

    /** Intercept the real HTTPS code path and assert the requested resume point. */
    private static final class TestConnection extends HttpURLConnection {
        TestConnection(URL url) { super(url); }
        @Override public void connect() {}
        @Override public void disconnect() {}
        @Override public boolean usingProxy() { return false; }
        @Override public int getResponseCode() {
            requests++;
            check(("bytes=" + expectedOffset + "-").equals(getRequestProperty("Range")), "Range");
            return status;
        }
        @Override public String getHeaderField(String key) {
            if ("Location".equals(key)) return "http://example.invalid/downgrade";
            if ("Content-Range".equals(key)) {
                return "bytes " + (wrongRange ? 0 : expectedOffset) + "-" + (TOTAL - 1) + "/" + TOTAL;
            }
            return null;
        }
        @Override public long getContentLengthLong() { return status == 206 ? TOTAL - expectedOffset : TOTAL; }
        @Override public InputStream getInputStream() throws IOException {
            FileInputStream stream = new FileInputStream(packageFile.toFile());
            if (status == 206) stream.getChannel().position(expectedOffset);
            return stream;
        }
    }

    public static void main(String[] args) throws Exception {
        packageFile = Path.of(args[0]);
        byte[] prefix;
        try (InputStream input = Files.newInputStream(packageFile)) {
            prefix = input.readNBytes(PREFIX);
        }
        check(prefix.length == PREFIX, "Need at least 16 KiB of the DLPK file");
        URL.setURLStreamHandlerFactory(protocol -> !"https".equals(protocol) ? null : new URLStreamHandler() {
            @Override protected HttpURLConnection openConnection(URL url) { return new TestConnection(url); }
        });
        Path root = Files.createTempDirectory("dl2-store-test-");
        try {
            testStore(root, prefix);
        } finally {
            try (Stream<Path> paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.delete(path);
            }
        }
    }

    private static void testStore(Path root, byte[] prefix) throws Exception {
        ModelStore store = new ModelStore(root.toFile());
        check(!store.isReady(), "empty store ready");
        expectError(() -> store.install(new ByteArrayInputStream(prefix), SILENT), "不完整");
        byte[] invalid = prefix.clone();
        System.arraycopy("../oops.bin".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, invalid, 43, 11);
        expectError(() -> store.install(new ByteArrayInputStream(invalid), SILENT), "原版模型包");
        check(!Files.exists(root.resolve("oops.bin")), "untrusted file name used");
        check(!store.directory().exists(), "partial directory published");

        expectedOffset = PREFIX;
        status = 302;
        expectError(() -> store.download(SILENT), "HTTPS");
        status = 206;
        wrongRange = true;
        expectError(() -> store.download(SILENT), "文件范围");
        wrongRange = false;
        status = 200; // Server ignores Range. Restart and cancel immediately after the header.
        try {
            store.download((text, progress) -> {
                if (text.startsWith("下载模型")) throw new InterruptedException();
            });
            throw new AssertionError("Cancellation ignored");
        } catch (InterruptedException expected) {
            check(!store.isReady(), "cancelled download ready");
        }

        expectedOffset = 2301;
        status = 206;
        Path real = packageFile;
        packageFile = root.resolve("corrupt.bin");
        try (RandomAccessFile file = new RandomAccessFile(packageFile.toFile(), "rw")) {
            file.write(prefix);
            file.setLength(TOTAL); // Correct header and size, wrong payload.
        }
        expectError(() -> store.download(SILENT), "校验失败");
        check(!store.directory().exists(), "corrupt download published");
        System.out.println("PASS: interrupted import, bad header, HTTPS downgrade, Range validation, "
                + "HTTP 200 fallback, cancellation, HTTP 206 resume, full-length corrupt payload");

        packageFile = real;
        if (Files.size(real) != TOTAL) {
            System.out.println("SKIP: success path requires complete model package");
            return;
        }
        expectError(() -> store.install(new ByteArrayInputStream(prefix), SILENT), "不完整");
        expectedOffset = PREFIX;
        int[] percent = {0};
        store.download((message, value) -> {
            check(value >= percent[0], "progress went backwards");
            check(store.isReady() == (value == 100), "non-atomic publication");
            percent[0] = value;
        });
        check(percent[0] == 100 && store.isReady(), "package not published");
        int previous = requests;
        new ModelStore(root.toFile()).download(SILENT);
        check(previous == requests, "unexpected network after restart");
        Files.delete(store.directory().toPath().resolve("vocab.bin"));
        check(!store.isReady(), "missing file not detected");
        try (InputStream input = Files.newInputStream(real)) {
            store.install(input, SILENT);
        }
        check(store.isReady(), "offline restore failed");
        System.out.println("PASS: verified publication, offline restart, missing file detection, offline import");
    }
}
