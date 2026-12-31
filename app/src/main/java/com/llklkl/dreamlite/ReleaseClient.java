package com.llklkl.dreamlite;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Blocking GitHub operations. Nothing runs until the user requests a check or download. */
class ReleaseClient {
    private static final String REPO = "llklkl/dreamlite2-android";
    private static final String API = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final String RELEASES = "https://github.com/" + REPO + "/releases/";
    private static final String APK = "dreamlite2.apk";
    private static final String LATEST = RELEASES + "latest/download/" + APK;
    private static final String DOWNLOAD = RELEASES + "download/";
    private static final Pattern VERSION = Pattern.compile("[vV]?(\\d{1,9}(?:\\.\\d{1,9}){1,3})");
    private static final Pattern CHECKSUM = Pattern.compile("([a-fA-F0-9]{64})[ \\t]+\\*?dreamlite2\\.apk");
    private static final int MAX_APK = 200 * 1024 * 1024;
    private volatile HttpURLConnection active;
    private volatile boolean cancelled;

    static final class Release {
        final String version;
        final long size;
        private final String url, digest;

        Release(String version, long size, String url, String digest) {
            this.version = version;
            this.size = size;
            this.url = url;
            this.digest = digest;
        }
    }

    interface Progress {
        void update(int percent) throws InterruptedException;
    }

    /** Once cancelled, discard this client. Never wait for socket close on the UI thread. */
    void cancel() {
        cancelled = true;
        HttpURLConnection connection = active;
        if (connection != null) new Thread(connection::disconnect, "Update-cancel").start();
    }

    private void checkCancelled() throws InterruptedException {
        if (cancelled || Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }

    private static String version(String tag) throws IOException {
        Matcher matcher = VERSION.matcher(tag);
        if (!matcher.matches()) throw new IOException("无法识别版本号，请查看 GitHub 发布页");
        return matcher.group(1);
    }

    private static boolean newer(String candidate, String installed) {
        String[] a = candidate.split("\\."), b = installed.split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int left = i < a.length ? Integer.parseInt(a[i]) : 0;
            int right = i < b.length ? Integer.parseInt(b[i]) : 0;
            if (left != right) return left > right;
        }
        return false;
    }

    Release check(String currentVersion) throws Exception {
        String installed = version(currentVersion);
        // The public API can be rate-limited on shared networks. A HEAD on the
        // repository's stable release link still resolves its exact version.
        String metadata = request(API, false, c -> readSmall(c, 512 * 1024));
        if (metadata == null) {
            String url = request(LATEST, true, c -> c.getHeaderField("Location"));
            if (url == null || !url.startsWith(DOWNLOAD) || !url.endsWith("/" + APK)
                    || url.length() <= DOWNLOAD.length() + APK.length() + 1) {
                throw new IOException("GitHub 限制了更新检查，请稍后再试");
            }
            String latest = version(url.substring(DOWNLOAD.length(), url.length() - APK.length() - 1));
            if (!newer(latest, installed)) return null;
            long size = request(url, true, HttpURLConnection::getContentLengthLong);
            return new Release(latest, checkedSize(size), url, null);
        }
        try {
            JSONObject data = new JSONObject(metadata);
            if (data.getBoolean("draft") || data.getBoolean("prerelease")) return null;
            String tag = data.getString("tag_name");
            String latest = version(tag);
            if (!newer(latest, installed)) return null;
            JSONArray assets = data.getJSONArray("assets");
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.getJSONObject(i);
                if (!APK.equals(asset.getString("name")) || !"uploaded".equals(asset.getString("state"))) continue;
                String url = DOWNLOAD + tag + "/" + APK;
                if (!url.equals(asset.getString("browser_download_url"))) throw new IOException("更新来源不正确");
                String digest = asset.isNull("digest") ? null : asset.getString("digest");
                if (digest != null && !digest.matches("sha256:[0-9a-fA-F]{64}")) {
                    throw new IOException("更新校验信息无效");
                }
                return new Release(latest, checkedSize(asset.getLong("size")), url,
                        digest == null ? null : digest.substring(7));
            }
            throw new IOException("最新版本还没有可下载的 APK");
        } catch (JSONException e) {
            throw new IOException("GitHub 返回的版本信息不完整", e);
        }
    }

    private static long checkedSize(long bytes) throws IOException {
        if (bytes <= 0 || bytes > MAX_APK) throw new IOException("安装包大小异常");
        return bytes;
    }

    void download(Release release, File target, Progress progress) throws Exception {
        checkCancelled();
        checkedSize(release.size);
        String expected = release.digest;
        if (expected == null) {
            String text = request(release.url + ".sha256", false, c -> readSmall(c, 1024));
            Matcher digest = CHECKSUM.matcher(text.trim());
            if (!digest.matches()) throw new IOException("安装包校验文件无效");
            expected = digest.group(1);
        }
        if (!target.createNewFile()) throw new IOException("无法创建更新文件，请重试");
        boolean verified = false;
        try {
            String actual = request(release.url, false, c -> transfer(c, release.size, target, progress));
            if (!expected.equalsIgnoreCase(actual)) throw new IOException("安装包校验失败，请重新下载");
            checkCancelled();
            progress.update(100);
            checkCancelled();
            verified = true;
        } finally {
            if (!verified) Files.deleteIfExists(target.toPath());
        }
    }

    private String transfer(HttpURLConnection c, long size, File target, Progress progress) throws Exception {
        long length = c.getContentLengthLong();
        if (length != -1 && length != size) throw new IOException("安装包大小不匹配");
        if (target.getParentFile().getUsableSpace() < size) throw new IOException("存储空间不足，无法下载更新");
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[64 * 1024];
        long total = 0;
        int percent = -1;
        try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(target)) {
            while (true) {
                checkCancelled();
                int n = in.read(buffer);
                if (n == -1) break;
                total += n;
                if (total > size) throw new IOException("安装包大小不匹配");
                digest.update(buffer, 0, n);
                out.write(buffer, 0, n);
                int next = (int) (total * 99 / size);
                if (next != percent) progress.update(next);
                percent = next;
            }
        }
        if (total != size) throw new IOException("安装包下载不完整，请重新下载");
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
        return hex.toString();
    }

    private String readSmall(HttpURLConnection c, int max) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        try (InputStream in = c.getInputStream()) {
            int n;
            while ((n = in.read(buffer)) != -1) {
                checkCancelled();
                if (bytes.size() + n > max) throw new IOException("更新信息超出大小限制");
                bytes.write(buffer, 0, n);
            }
        }
        return bytes.toString(StandardCharsets.UTF_8.name());
    }

    private interface Reader<T> {
        T read(HttpURLConnection connection) throws Exception;
    }

    private <T> T request(String address, boolean head, Reader<T> reader) throws Exception {
        URL url = new URL(address);
        for (int hop = 0; hop < 5; hop++) {
            if (hop == 0 ? !address.equals(API) && !address.equals(LATEST) && !address.startsWith(DOWNLOAD)
                    : !isAssetHost(url)) {
                throw new IOException("已拒绝非 GitHub 更新链接");
            }
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            active = c;
            try {
                checkCancelled();
                c.setConnectTimeout(12000);
                c.setReadTimeout(20000);
                c.setRequestMethod(head ? "HEAD" : "GET");
                c.setUseCaches(false);
                c.setInstanceFollowRedirects(false);
                c.setRequestProperty("User-Agent", "DreamLite2-Android");
                c.setRequestProperty("Accept-Encoding", "identity");
                int status = c.getResponseCode();
                checkCancelled();
                if (status == 403 || status == 429) {
                    if (address.equals(API) && (status == 429 || "0".equals(c.getHeaderField("X-RateLimit-Remaining")))) {
                        return null;
                    }
                    throw new IOException("GitHub 限制了访问，请稍后再试");
                }
                if (status == 404) throw new IOException("GitHub 上暂时没有可用的更新文件");
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    if (address.equals(LATEST)) return reader.read(c);
                    String next = c.getHeaderField("Location");
                    if (address.equals(API) || next == null) throw new IOException("更新链接异常");
                    url = new URL(url, next);
                    continue;
                }
                if (status != 200) throw new IOException("访问 GitHub 失败（HTTP " + status + "）");
                return reader.read(c);
            } catch (SocketTimeoutException e) {
                throw new IOException("连接 GitHub 超时，请稍后重试", e);
            } catch (UnknownHostException | java.net.SocketException | javax.net.ssl.SSLException e) {
                throw new IOException("无法连接 GitHub，请检查网络后重试", e);
            } finally {
                active = null;
                c.disconnect();
                checkCancelled();
            }
        }
        throw new IOException("更新链接重定向过多");
    }

    private static boolean isAssetHost(URL url) {
        return "https".equals(url.getProtocol()) && url.getUserInfo() == null
                && (url.getPort() == -1 || url.getPort() == 443)
                && ("release-assets.githubusercontent.com".equals(url.getHost())
                || "objects.githubusercontent.com".equals(url.getHost()));
    }
}
