package cn.genesis.editor.service;

import cn.genesis.editor.model.ArticleDocument;
import cn.genesis.editor.model.AssetMeta;
import cn.genesis.editor.model.DocNode;
import cn.genesis.editor.util.Ids;
import cn.genesis.editor.util.IoUtil;
import cn.genesis.editor.util.Json;
import cn.genesis.editor.util.Log;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** 历史版本服务：每个版本保存为数据目录 versions/&lt;docId&gt;/&lt;versionId&gt;.json（含元数据与当时的文档 JSON）。 */
public final class HistoryService {
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
    private final Path dir;

    public HistoryService(AppPaths paths) {
        this.dir = paths.versionsDir;
    }

    private static String safe(String s) {
        return s == null ? "x" : s.replaceAll("[^a-zA-Z0-9_-]", "_");
    }

    private Path docDir(String docId) { return dir.resolve(safe(docId)); }

    public synchronized String create(String docId, String docJson, String kind, String note) {
        try {
            ArticleDocument doc = Json.read(docJson, ArticleDocument.class);
            int chars = 0, images = 0;
            for (DocNode ch : doc.chapters) {
                int[] c = count(ch);
                chars += c[0];
                images += c[1];
            }
            ObjectNode meta = Json.obj();
            String id = Ids.versionId();
            long now = System.currentTimeMillis();
            meta.put("id", id);
            meta.put("ts", now);
            meta.put("timeText", TIME_FMT.format(Instant.ofEpochMilli(now)));
            meta.put("kind", kind == null || kind.isBlank() ? "manual" : kind);
            meta.put("note", note == null ? "" : note);
            meta.put("marked", false);
            meta.put("title", doc.title == null ? "" : doc.title);
            meta.put("chars", chars);
            meta.put("images", images);
            meta.put("size", docJson.getBytes(StandardCharsets.UTF_8).length);
            ObjectNode file = Json.obj();
            file.set("meta", meta);
            file.set("doc", Json.tree(docJson));
            Path d = docDir(docId);
            Files.createDirectories(d);
            IoUtil.writeAtomic(d.resolve(id + ".json"), Json.write(file).getBytes(StandardCharsets.UTF_8));
            prune(d);
            return Json.write(meta);
        } catch (Exception e) {
            Log.error("创建历史版本失败", e);
            return null;
        }
    }

    private static int[] count(DocNode n) {
        int[] r = new int[2];
        walk(n, r);
        return r;
    }

    private static void walk(DocNode n, int[] r) {
        if (n == null) return;
        if (n.isImage()) { r[1]++; return; }
        if (n.runs != null) { for (var run : n.runs) if (run.text != null) r[0] += run.text.length(); }
        else if (n.text != null) r[0] += n.text.length();
        if (n.kids != null) for (DocNode k : n.kids) walk(k, r);
    }

    private List<ObjectNode> loadAll(Path d) {
        List<ObjectNode> out = new ArrayList<>();
        if (!Files.isDirectory(d)) return out;
        try (Stream<Path> s = Files.list(d)) {
            s.filter(p -> p.getFileName().toString().endsWith(".json")).forEach(p -> {
                try {
                    JsonNode n = Json.treeOrNull(Files.readString(p, StandardCharsets.UTF_8));
                    if (n != null && n.has("meta")) out.add((ObjectNode) n.get("meta"));
                } catch (Exception ignored) { }
            });
        } catch (IOException ignored) { }
        out.sort(Comparator.comparingLong((ObjectNode m) -> m.path("ts").asLong(0)).reversed());
        return out;
    }

    public synchronized String list(String docId) {
        ArrayNode a = Json.arr();
        loadAll(docDir(docId)).forEach(a::add);
        return Json.write(a);
    }

    public synchronized String read(String docId, String versionId) {
        Path f = docDir(docId).resolve(safe(versionId) + ".json");
        try {
            if (!Files.exists(f)) return null;
            JsonNode n = Json.tree(Files.readString(f, StandardCharsets.UTF_8));
            if (n == null || !n.has("doc")) return null;
            ObjectNode out = Json.obj();
            out.set("meta", n.get("meta"));
            out.set("doc", n.get("doc"));
            return Json.write(out);
        } catch (Exception e) {
            Log.warn("读取历史版本失败: " + e.getMessage());
            return null;
        }
    }

    /** mark: "1" 标为重要，"0" 取消；其他值保持不变。note 非 null 时更新备注。 */
    public synchronized boolean updateNote(String docId, String versionId, String mark, String note) {
        Path f = docDir(docId).resolve(safe(versionId) + ".json");
        try {
            if (!Files.exists(f)) return false;
            ObjectNode n = (ObjectNode) Json.tree(Files.readString(f, StandardCharsets.UTF_8));
            ObjectNode meta = (ObjectNode) n.get("meta");
            if ("1".equals(mark)) meta.put("marked", true);
            else if ("0".equals(mark)) meta.put("marked", false);
            if (note != null) meta.put("note", note);
            IoUtil.writeAtomic(f, Json.write(n).getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (Exception e) {
            Log.warn("更新历史版本失败: " + e.getMessage());
            return false;
        }
    }

    public synchronized boolean delete(String docId, String versionId) {
        if (versionId == null || versionId.isBlank()) return false;
        try { return Files.deleteIfExists(docDir(docId).resolve(safe(versionId) + ".json")); }
        catch (IOException e) { return false; }
    }

    /** 清理：自动类快照最多保留 60 个，避免历史版本无限增长（重要 / 手动版本不清理）。 */
    private void prune(Path d) {
        List<ObjectNode> metas = loadAll(d);
        int autoKept = 0;
        for (ObjectNode m : metas) {
            boolean manual = "manual".equals(m.path("kind").asText("")) || m.path("marked").asBoolean(false);
            if (manual) continue;
            if (++autoKept > 60) {
                try { Files.deleteIfExists(d.resolve(safe(m.path("id").asText("")) + ".json")); } catch (IOException ignored) { }
            }
        }
    }
}
