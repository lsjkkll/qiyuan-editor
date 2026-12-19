package cn.genesis.editor.service;

import cn.genesis.editor.GenesisApp;
import cn.genesis.editor.util.Json;
import cn.genesis.editor.util.Log;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 检查更新：读取 GitHub 公共仓库的最新 Release 信息并与当前版本比对。
 * 仅在启动时（可在设置中关闭）或用户点击「检查更新」时访问 api.github.com，不上传任何本地数据。
 */
public final class UpdateService {
    public static final String REPO = "lsjkkll/qiyuan-editor";
    public static final String RELEASES_LATEST_API = "https://api.github.com/repos/" + REPO + "/releases/latest";
    public static final String RELEASES_PAGE = "https://github.com/" + REPO + "/releases";
    private static final int MAX_RESPONSE = 512 * 1024;

    private final GenesisApp app;

    public UpdateService(GenesisApp app) {
        this.app = app;
    }

    /** 去掉前缀 v/V，仅保留版本号。 */
    public static String stripV(String v) {
        if (v == null) return "";
        String s = v.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        int dash = s.indexOf('-');
        if (dash >= 0) s = s.substring(0, dash);
        return s.trim();
    }

    /** 语义化版本比较：返回负数表示 a&lt;b，0 相等，正数 a&gt;b。非数字段按 0 处理。 */
    public static int compareVersions(String a, String b) {
        String[] pa = stripV(a).split("\\.");
        String[] pb = stripV(b).split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length ? parsePart(pa[i]) : 0;
            int vb = i < pb.length ? parsePart(pb[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    private static int parsePart(String s) {
        StringBuilder d = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') d.append(c); else break;
        }
        if (d.length() == 0) return 0;
        try { return Integer.parseInt(d.toString()); } catch (Exception e) { return 0; }
    }

    /** latest 是否比 current 更新。 */
    public static boolean isNewer(String latest, String current) {
        return compareVersions(latest, current) > 0;
    }

    /** 解析 GitHub releases/latest 返回的 JSON。 */
    public static ObjectNode parseLatest(String json) throws IOException {
        JsonNode n = Json.treeOrNull(json);
        if (n == null || !n.isObject()) throw new IOException("服务器返回数据无法解析");
        String tag = n.path("tag_name").asText("").trim();
        if (tag.isEmpty()) throw new IOException("未找到版本标签");
        ObjectNode o = Json.obj();
        o.put("tag", tag);
        o.put("latestVersion", stripV(tag));
        o.put("name", n.path("name").asText(""));
        String html = n.path("html_url").asText("");
        if (html.isBlank()) html = "https://github.com/" + REPO + "/releases/tag/" + tag;
        o.put("htmlUrl", html);
        o.put("publishedAt", n.path("published_at").asText(""));
        String body = n.path("body").asText("");
        if (body.length() > 1800) body = body.substring(0, 1800) + "…";
        o.put("notes", body);
        ArrayNode assets = Json.arr();
        JsonNode as = n.path("assets");
        if (as.isArray()) {
            for (JsonNode a : as) {
                ObjectNode x = Json.obj();
                x.put("name", a.path("name").asText(""));
                x.put("url", a.path("browser_download_url").asText(""));
                x.put("size", a.path("size").asLong(0));
                assets.add(x);
            }
        }
        o.set("assets", assets);
        return o;
    }

    /** 计算检查结果 JSON（供异步回调与测试使用）。 */
    public static ObjectNode buildResult(String latestJson, String currentVersion, boolean manual) {
        ObjectNode result = Json.obj();
        result.put("currentVersion", currentVersion);
        result.put("manual", manual);
        try {
            ObjectNode info = parseLatest(latestJson);
            result.setAll(info);
            String latest = info.path("latestVersion").asText("");
            result.put("hasUpdate", isNewer(latest, currentVersion));
        } catch (Throwable e) {
            result.put("hasUpdate", false);
            result.put("error", e.getMessage() == null ? "检查更新失败" : e.getMessage());
        }
        return result;
    }

    /**
     * 获取最新 Release 的 JSON：优先使用 GitHub API；若匿名 API 被限流（HTTP 403/429，共享出口 IP 常见），
     * 退回到 github.com/<repo>/releases/latest 的 302 重定向解析版本标签，并按约定拼出下载链接。
     */
    public static String fetchLatestJson() throws IOException {
        try {
            return httpGet(RELEASES_LATEST_API);
        } catch (IOException e) {
            String m = String.valueOf(e.getMessage());
            if (m.contains("HTTP 403") || m.contains("HTTP 429")) {
                Log.warn("GitHub API 限流（" + m + "），改用 releases/latest 重定向查询版本");
                return latestJsonViaRedirect();
            }
            throw e;
        }
    }

    /** 通过 releases/latest 的 302 重定向获取最新版本标签（不依赖 API 配额）。 */
    static String latestJsonViaRedirect() throws IOException {
        URL url = new URL("https://github.com/" + REPO + "/releases/latest");
        HttpURLConnection con = (HttpURLConnection) url.openConnection();
        con.setInstanceFollowRedirects(false);
        con.setConnectTimeout(6000);
        con.setReadTimeout(9000);
        con.setRequestProperty("User-Agent", "GenesisEditor-Updater/" + GenesisApp.VERSION);
        try {
            int code = con.getResponseCode();
            String loc = con.getHeaderField("Location");
            if (loc == null || loc.isBlank()) throw new IOException("未能获取最新版本信息（HTTP " + code + "）");
            String tag = parseRedirectTag(loc);
            if (tag.isEmpty()) throw new IOException("未能解析最新版本号");
            return buildRedirectReleaseJson(tag);
        } finally {
            con.disconnect();
        }
    }

    /** 从重定向地址中解析版本标签：https://github.com/o/r/releases/tag/v1.0.1 → v1.0.1 */
    public static String parseRedirectTag(String location) {
        if (location == null) return "";
        int i = location.indexOf("/releases/tag/");
        if (i < 0) return "";
        String tag = location.substring(i + "/releases/tag/".length());
        int q = tag.indexOf('?'); if (q >= 0) tag = tag.substring(0, q);
        int h = tag.indexOf('#'); if (h >= 0) tag = tag.substring(0, h);
        int slash = tag.indexOf('/'); if (slash >= 0) tag = tag.substring(0, slash);
        tag = tag.trim();
        try { return java.net.URLDecoder.decode(tag, StandardCharsets.UTF_8); } catch (Exception e) { return tag; }
    }

    /** 按本仓库的附件命名约定，由版本标签构造与 releases/latest API 等价的 JSON（用于 API 限流时的回退）。 */
    public static String buildRedirectReleaseJson(String tag) {
        String ver = stripV(tag);
        String folder = "https://github.com/" + REPO + "/releases/download/" + tag + "/";
        ObjectNode o = Json.obj();
        o.put("tag_name", tag);
        o.put("name", "");
        o.put("html_url", "https://github.com/" + REPO + "/releases/tag/" + tag);
        o.put("body", "");
        o.put("published_at", "");
        ArrayNode as = o.putArray("assets");
        ObjectNode a1 = Json.obj();
        a1.put("name", "GenesisEditor-Setup-" + ver + ".exe");
        a1.put("browser_download_url", folder + "GenesisEditor-Setup-" + ver + ".exe");
        a1.put("size", 0);
        as.add(a1);
        ObjectNode a2 = Json.obj();
        a2.put("name", "GenesisEditor-Portable-" + ver + "-win-x64.zip");
        a2.put("browser_download_url", folder + "GenesisEditor-Portable-" + ver + "-win-x64.zip");
        a2.put("size", 0);
        as.add(a2);
        return Json.write(o);
    }

    /** 异步检查更新，完成后调用 window.__genesisAPI.onUpdateInfo(resultJson)。 */
    public void check(boolean manual) {
        GenesisApp.pool.submit(() -> {
            ObjectNode result;
            try {
                String json = fetchLatestJson();
                result = buildResult(json, GenesisApp.VERSION, manual);
            } catch (Throwable e) {
                Log.warn("检查更新失败: " + e.getMessage());
                result = Json.obj();
                result.put("currentVersion", GenesisApp.VERSION);
                result.put("manual", manual);
                result.put("hasUpdate", false);
                result.put("error", describeError(e));
            }
            GenesisApp.callApi("onUpdateInfo", Json.write(result));
        });
    }

    private static String describeError(Throwable e) {
        String m = e.getMessage();
        if (m == null || m.isBlank()) return "网络不可用或无法连接 GitHub";
        return m;
    }

    private static String httpGet(String urlStr) throws IOException {
        URL url = new URL(urlStr);
        if (!"https".equalsIgnoreCase(url.getProtocol())) throw new IOException("仅支持 https 地址");
        HttpURLConnection con = (HttpURLConnection) url.openConnection();
        con.setInstanceFollowRedirects(true);
        con.setConnectTimeout(6000);
        con.setReadTimeout(9000);
        con.setRequestProperty("User-Agent", "GenesisEditor-Updater/" + GenesisApp.VERSION);
        con.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            int code = con.getResponseCode();
            if (code != 200) throw new IOException("GitHub 返回 HTTP " + code);
            try (InputStream in = con.getInputStream()) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n, total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_RESPONSE) throw new IOException("返回数据过大");
                    bo.write(buf, 0, n);
                }
                return bo.toString(StandardCharsets.UTF_8);
            }
        } finally {
            con.disconnect();
        }
    }
}
