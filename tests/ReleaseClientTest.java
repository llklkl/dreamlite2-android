package com.llklkl.dreamlite;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Queue;

/** Standalone JVM regression test, using org.json. All network responses are local fixtures. */
public final class ReleaseClientTest {
    private static final String API = "https://api.github.com/repos/llklkl/dreamlite2-android/releases/latest";
    private static final String BASE = "https://github.com/llklkl/dreamlite2-android/releases/";
    private static final String APK = BASE + "download/v1.0.10/dreamlite2.apk";
    private static final String CDN = "https://release-assets.githubusercontent.com/asset?signature=example";
    private static final String SHA = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    private static final String JSON = "{\"tag_name\":\"v1.0.10\",\"draft\":false,\"prerelease\":false,"
            + "\"assets\":[{\"name\":\"dreamlite2.apk\",\"state\":\"uploaded\",\"size\":3,"
            + "\"browser_download_url\":\"" + APK + "\",\"digest\":\"sha256:" + SHA + "\"}]}";
    private static final Queue<Response> replies = new ArrayDeque<>();
    private static final ReleaseClient.Progress silent = p -> {};

    private static class Response extends HttpURLConnection {
        final String method, body;
        final int status;
        Response(String method, String url, int status, String body) throws IOException {
            super(new URL(url));
            this.method = method;
            this.status = status;
            this.body = body;
        }
        @Override public void connect() {}
        @Override public void disconnect() {}
        @Override public boolean usingProxy() { return false; }
        @Override public int getResponseCode() {
            check(method.equals(getRequestMethod()) && !getInstanceFollowRedirects(), "request setup");
            return status;
        }
        @Override public String getHeaderField(String key) {
            if ("Location".equals(key)) return body;
            if ("X-RateLimit-Remaining".equals(key)) return "0";
            return null;
        }
        @Override public long getContentLengthLong() { return method.equals("HEAD") ? 3 : -1; }
        @Override public InputStream getInputStream() {
            check(status == 200 && method.equals("GET"), "unexpected body request");
            return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private interface Work { void run() throws Exception; }

    private static void error(String message, Work action) throws Exception {
        try {
            action.run();
            throw new AssertionError("Expected error " + message);
        } catch (IOException e) {
            check(e.getMessage().contains(message), e.toString());
        }
    }

    private static void get(String url, int status, String body) throws IOException {
        replies.add(new Response("GET", url, status, body));
    }

    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(protocol -> !"https".equals(protocol) ? null : new URLStreamHandler() {
            @Override protected HttpURLConnection openConnection(URL url) {
                Response reply = replies.remove();
                check(reply.getURL().toExternalForm().equals(url.toExternalForm()), "unexpected URL " + url);
                return reply;
            }
        });
        Path dir = Files.createTempDirectory("release-client");
        Path file = dir.resolve("update.apk");
        try {
            run(file);
            check(replies.isEmpty(), "unused responses");
            System.out.println("ReleaseClient checks passed");
        } finally {
            Files.deleteIfExists(file);
            Files.delete(dir);
        }
    }

    private static void run(Path file) throws Exception {
        ReleaseClient client = new ReleaseClient();
        get(API, 200, JSON);
        ReleaseClient.Release release = client.check("1.0.9");
        check("1.0.10".equals(release.version) && release.size == 3, "numeric comparison");
        for (String version : new String[]{"1.0.10", "1.0.10.0", "v1.1.0", "2.0"}) {
            get(API, 200, JSON);
            check(client.check(version) == null, version);
        }
        for (String field : new String[]{"draft", "prerelease"}) {
            get(API, 200, JSON.replace(field + "\":false", field + "\":true"));
            check(client.check("1.0.0") == null, "unstable release");
        }
        get(API, 200, JSON.replace(APK, "https://example.org/dreamlite2.apk"));
        error("来源", () -> client.check("1.0.2"));
        get(API, 200, JSON.replace("\"size\":3", "\"size\":300000000"));
        error("大小", () -> client.check("1.0.2"));
        get(API, 404, "");
        error("暂时没有", () -> client.check("1.0.2"));
        get(API, 200, "not-json");
        error("版本信息", () -> client.check("1.0.2"));

        for (String unsafe : Arrays.asList("http://release-assets.githubusercontent.com/file",
                CDN.replace(".com", ".com.bad.example"), "https://release-assets.githubusercontent.com@evil.invalid/path")) {
            get(APK, 302, unsafe);
            error("非 GitHub", () -> client.download(release, file.toFile(), silent));
            check(!Files.exists(file), "redirect cleanup");
        }
        for (String content : new String[]{"ab", "abcd", "abd"}) {
            get(APK, 200, content);
            error(content.length() == 3 ? "校验" : "安装包", () -> client.download(release, file.toFile(), silent));
            check(!Files.exists(file), "bad download retained");
        }
        get(APK, 200, "abc");
        try {
            ReleaseClient cancelled = new ReleaseClient();
            cancelled.download(release, file.toFile(), p -> cancelled.cancel());
            throw new AssertionError("ignored cancel");
        } catch (InterruptedException expected) {
            check(!Files.exists(file), "cancellation cleanup");
        }

        // A shared network has hit GitHub's anonymous REST quota.
        get(API, 403, "");
        replies.add(new Response("HEAD", BASE + "latest/download/dreamlite2.apk", 302, APK));
        replies.add(new Response("HEAD", APK, 302, CDN));
        replies.add(new Response("HEAD", CDN, 200, ""));
        ReleaseClient.Release fallback = client.check("1.0.2");
        check(fallback.size == 3 && fallback.version.equals("1.0.10"), "HEAD metadata");
        get(APK + ".sha256", 200, SHA + "  bad.apk\n");
        error("校验文件", () -> client.download(fallback, file.toFile(), silent));
        get(APK + ".sha256", 200, SHA + "  dreamlite2.apk\n");
        get(APK, 302, CDN);
        get(CDN, 200, "abc");
        int[] last = {-1};
        client.download(fallback, file.toFile(), p -> {
            check(p > last[0] && p <= 100, "non-monotonic progress");
            last[0] = p;
        });
        check(last[0] == 100 && "abc".equals(Files.readString(file)), "verified result");
        error("创建", () -> client.download(release, file.toFile(), silent));
        check("abc".equals(Files.readString(file)), "overwrote existing APK");
    }
}
