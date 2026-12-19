package cn.genesis.editor.service;

import cn.genesis.editor.model.AssetMeta;
import cn.genesis.editor.util.Ids;
import cn.genesis.editor.util.IoUtil;
import cn.genesis.editor.util.Json;
import cn.genesis.editor.util.Log;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** 素材库：长期保存常用图片、HTML 片段或整块内容，保存在数据目录 library/ 中。 */
public final class LibraryService {
    private static final int MAX_HTML = 200_000;
    private final Path dir;
    private final SessionRegistry registry;
    private final ArrayNode index = Json.arr();

    public LibraryService(AppPaths paths, SessionRegistry registry) {
        this.dir = paths.libraryDir;
        this.registry = registry;
        load();
    }

    private synchronized void load() {
        try {
            Path f = dir.resolve("index.json");
            if (Files.exists(f)) {
                JsonNode n = Json.treeOrNull(Files.readString(f, StandardCharsets.UTF_8));
                if (n != null && n.isArray()) { index.removeAll(); n.forEach(x -> { if (x.isObject()) index.add(x); }); }
            }
        } catch (Exception e) { Log.warn("读取素材库索引失败: " + e.getMessage()); }
    }

    private synchronized void save() {
        try { IoUtil.writeAtomic(dir.resolve("index.json"), Json.write(index).getBytes(StandardCharsets.UTF_8)); }
        catch (Exception e) { Log.warn("保存素材库索引失败: " + e.getMessage()); }
    }

    private static String safeId(String id) {
        return id == null ? "" : id.replaceAll("[^a-zA-Z0-9_-]", "");
    }

    private ObjectNode find(String id) {
        for (JsonNode n : index) if (n.isObject() && id.equals(n.path("id").asText(""))) return (ObjectNode) n;
        return null;
    }

    public synchronized String list() {
        ArrayNode out = Json.arr();
        for (JsonNode n : index) {
            ObjectNode o = Json.obj();
            for (String k : new String[]{"id", "name", "type", "category", "createdAt", "size", "width", "height"}) {
                if (n.has(k)) o.set(k, n.get(k));
            }
            out.add(o);
        }
        return Json.write(out);
    }

    public synchronized String addImage(String docId, String assetId, String name, String category) {
        try {
            DocSession s = registry.get(docId);
            if (s == null) return Json.write(Json.obj("ok", false, "error", "文档未打开"));
            byte[] data = s.store.bytes(assetId);
            AssetMeta m = s.store.meta(assetId);
            if (data == null || m == null) return Json.write(Json.obj("ok", false, "error", "图片不存在"));
            String id = "lib" + Ids.versionId().substring(1, 11);
            String file = id + ".bin";
            IoUtil.writeAtomic(dir.resolve(file), data);
            ObjectNode e = Json.obj();
            e.put("id", id);
            e.put("name", name == null || name.isBlank() ? (m.name != null ? m.name : "图片") : name.trim());
            e.put("type", "image");
            e.put("category", category == null || category.isBlank() ? "图片" : category);
            e.put("createdAt", System.currentTimeMillis());
            e.put("size", data.length);
            e.put("width", m.width);
            e.put("height", m.height);
            e.put("mime", m.mime);
            e.put("file", file);
            index.add(e);
            save();
            return Json.write(Json.obj("ok", true, "id", id));
        } catch (Exception ex) {
            Log.error("收藏图片到素材库失败", ex);
            return Json.write(Json.obj("ok", false, "error", ex.getMessage()));
        }
    }

    public synchronized String addHtml(String name, String html, String category) {
        try {
            if (html == null || html.isBlank()) return Json.write(Json.obj("ok", false, "error", "内容为空"));
            if (html.length() > MAX_HTML) return Json.write(Json.obj("ok", false, "error", "内容过大"));
            String id = "lib" + Ids.versionId().substring(1, 11);
            ObjectNode e = Json.obj();
            e.put("id", id);
            e.put("name", name == null || name.isBlank() ? "HTML 片段" : name.trim());
            e.put("type", "html");
            e.put("category", category == null || category.isBlank() ? "模块" : category);
            e.put("createdAt", System.currentTimeMillis());
            e.put("size", html.length());
            IoUtil.writeAtomic(dir.resolve(id + ".html"), html.getBytes(StandardCharsets.UTF_8));
            index.add(e);
            save();
            return Json.write(Json.obj("ok", true, "id", id));
        } catch (Exception ex) {
            return Json.write(Json.obj("ok", false, "error", ex.getMessage()));
        }
    }

    public synchronized String addDoc(String docId, String docJson, String name, String category) {
        try {
            JsonNode doc = Json.tree(docJson);
            JsonNode chapters = doc.get("chapters");
            if (chapters == null || !chapters.isArray()) return Json.write(Json.obj("ok", false, "error", "文档内容无效"));
            String id = "lib" + Ids.versionId().substring(1, 11);
            ObjectNode store = Json.obj();
            store.set("nodes", chapters);
            IoUtil.writeAtomic(dir.resolve(id + ".json"), Json.write(store).getBytes(StandardCharsets.UTF_8));
            ObjectNode e = Json.obj();
            e.put("id", id);
            e.put("name", name == null || name.isBlank() ? "内容模块" : name.trim());
            e.put("type", "doc");
            e.put("category", category == null || category.isBlank() ? "模块" : category);
            e.put("createdAt", System.currentTimeMillis());
            index.add(e);
            save();
            return Json.write(Json.obj("ok", true, "id", id));
        } catch (Exception ex) {
            return Json.write(Json.obj("ok", false, "error", ex.getMessage()));
        }
    }

    public synchronized String get(String id) {
        id = safeId(id);
        ObjectNode e = find(id);
        if (e == null) return null;
        ObjectNode out = e.deepCopy();
        try {
            if ("html".equals(e.path("type").asText(""))) {
                Path f = dir.resolve(id + ".html");
                if (Files.exists(f)) out.put("html", Files.readString(f, StandardCharsets.UTF_8));
            } else if ("doc".equals(e.path("type").asText(""))) {
                Path f = dir.resolve(id + ".json");
                if (Files.exists(f)) {
                    JsonNode n = Json.tree(Files.readString(f, StandardCharsets.UTF_8));
                    if (n != null && n.has("nodes")) out.set("nodes", n.get("nodes"));
                }
            }
        } catch (Exception ex) {
            Log.warn("读取素材失败: " + ex.getMessage());
        }
        return Json.write(out);
    }

    public synchronized String remove(String id) {
        id = safeId(id);
        boolean found = false;
        for (int i = 0; i < index.size(); i++) {
            JsonNode n = index.get(i);
            if (n.isObject() && id.equals(n.path("id").asText(""))) { index.remove(i); found = true; break; }
        }
        if (!found) return "false";
        save();
        for (String ext : new String[]{".bin", ".html", ".json"}) {
            try { Files.deleteIfExists(dir.resolve(id + ext)); } catch (Exception ignored) { }
        }
        return "true";
    }

    public byte[] imageBytes(String id) {
        id = safeId(id);
        if (id.isEmpty()) return null;
        try {
            Path f = dir.resolve(id + ".bin");
            return Files.exists(f) ? Files.readAllBytes(f) : null;
        } catch (Exception e) { return null; }
    }
}
