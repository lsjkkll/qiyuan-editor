package cn.genesis.editor.service;

import cn.genesis.editor.GenesisApp;
import cn.genesis.editor.model.AssetMeta;
import cn.genesis.editor.util.Ids;
import cn.genesis.editor.util.IoUtil;
import cn.genesis.editor.util.Json;
import cn.genesis.editor.util.Log;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import javafx.stage.FileChooser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** 模板服务：自定义模板保存为数据目录 templates/&lt;id&gt;.json（.gtpl 为同一 JSON 格式，可导入导出）。 */
public final class TemplateService {
    public static final String FORMAT = "genesis-template";
    private static final long MAX_TEMPLATE_BYTES = 80L * 1024 * 1024;
    private static final long MAX_EMBED_TOTAL = 24L * 1024 * 1024;
    private static final long MAX_EMBED_ONE = 5L * 1024 * 1024;
    private final Path dir;
    private final SessionRegistry registry;

    public TemplateService(AppPaths paths, SessionRegistry registry) {
        this.dir = paths.templatesDir;
        this.registry = registry;
    }

    private static String safeId(String id) { return id == null ? "" : id.replaceAll("[^a-zA-Z0-9_-]", ""); }

    private ObjectNode readFile(Path f) {
        try {
            return (ObjectNode) Json.tree(Files.readString(f, StandardCharsets.UTF_8));
        } catch (Exception e) { return null; }
    }

    private static int[] stats(JsonNode node, int[] acc) {
        if (node == null) return acc;
        if (node.isObject()) {
            if (node.has("pic") || node.has("remoteSrc") || node.path("missing").asBoolean(false)) { acc[1]++; }
            else if (node.has("runs") && node.get("runs").isArray()) {
                for (JsonNode r : node.get("runs")) acc[0] += r.path("text").asText("").length();
            } else if (node.has("text") && node.get("text").isTextual() && !node.has("kids")) {
                acc[0] += node.get("text").asText("").length();
            }
            JsonNode kids = node.get("kids");
            if (kids != null && kids.isArray()) for (JsonNode k : kids) stats(k, acc);
        }
        return acc;
    }

    private ObjectNode metaOf(ObjectNode tpl) {
        ObjectNode m = Json.obj();
        m.put("id", tpl.path("id").asText(""));
        m.put("name", tpl.path("name").asText("未命名模板"));
        m.put("desc", tpl.path("desc").asText(""));
        m.put("category", tpl.path("category").asText("我的模板"));
        m.put("builtin", false);
        m.put("createdAt", tpl.path("createdAt").asLong(0));
        JsonNode doc = tpl.get("doc");
        int[] acc = new int[2];
        int chapters = 0;
        if (doc != null && doc.isObject()) {
            JsonNode chs = doc.get("chapters");
            if (chs != null && chs.isArray()) { chapters = chs.size(); for (JsonNode c : chs) stats(c, acc); }
        }
        m.put("chapters", chapters);
        m.put("chars", acc[0]);
        m.put("images", acc[1]);
        return m;
    }

    public synchronized String list() {
        List<ObjectNode> out = new ArrayList<>();
        try (Stream<Path> s = Files.list(dir)) {
            s.filter(p -> p.getFileName().toString().endsWith(".json")).forEach(p -> {
                ObjectNode t = readFile(p);
                if (t != null && t.has("doc")) out.add(metaOf(t));
            });
        } catch (Exception e) { Log.warn("读取模板列表失败: " + e.getMessage()); }
        out.sort(Comparator.comparingLong((ObjectNode m) -> m.path("createdAt").asLong(0)).reversed());
        ArrayNode a = Json.arr();
        out.forEach(a::add);
        return Json.write(a);
    }

    public synchronized String get(String id) {
        Path f = dir.resolve(safeId(id) + ".json");
        if (!Files.exists(f)) return null;
        try { return Files.readString(f, StandardCharsets.UTF_8); }
        catch (Exception e) { return null; }
    }

    private static void collectPics(JsonNode node, List<String> out) {
        if (node == null) return;
        if (node.isObject()) {
            if (node.has("pic") && node.get("pic").isTextual()) {
                String p = node.get("pic").asText();
                if (!out.contains(p)) out.add(p);
            }
            JsonNode kids = node.get("kids");
            if (kids != null && kids.isArray()) for (JsonNode k : kids) collectPics(k, out);
        }
    }

    public synchronized String save(String payloadJson) {
        try {
            JsonNode p = Json.tree(payloadJson);
            String docId = p.path("docId").asText("");
            String name = p.path("name").asText("").trim();
            String desc = p.path("desc").asText("").trim();
            JsonNode doc = p.get("doc");
            if (name.isEmpty()) name = "我的模板";
            if (doc == null || !doc.isObject() || doc.get("chapters") == null) return Json.write(Json.obj("ok", false, "error", "文档内容无效"));
            String id = "t" + Ids.versionId().substring(1, 11);
            ObjectNode tpl = Json.obj();
            tpl.put("format", FORMAT);
            tpl.put("version", 1);
            tpl.put("id", id);
            tpl.put("name", name.length() > 40 ? name.substring(0, 40) : name);
            tpl.put("desc", desc.length() > 120 ? desc.substring(0, 120) : desc);
            tpl.put("category", "我的模板");
            tpl.put("builtin", false);
            tpl.put("createdAt", System.currentTimeMillis());
            ObjectNode docCopy = ((ObjectNode) doc).deepCopy();
            docCopy.remove("docId");
            tpl.set("doc", docCopy);
            // 内嵌引用到的图片（有大小上限，超出则跳过并在提示中说明）
            ObjectNode assets = Json.obj();
            DocSession s = registry.get(docId);
            int skipped = 0;
            long total = 0;
            if (s != null) {
                List<String> pics = new ArrayList<>();
                JsonNode chs = docCopy.get("chapters");
                if (chs != null && chs.isArray()) for (JsonNode ch : chs) collectPics(ch, pics);
                for (String pic : pics) {
                    if (pic.startsWith("@")) continue;
                    byte[] data = s.store.bytes(pic);
                    AssetMeta m = s.store.meta(pic);
                    if (data == null || m == null) continue;
                    if (data.length > MAX_EMBED_ONE || total + data.length > MAX_EMBED_TOTAL) { skipped++; continue; }
                    String mime = m.mime != null ? m.mime : "image/png";
                    assets.put(pic, "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(data));
                    total += data.length;
                }
            }
            if (assets.size() > 0) tpl.set("assets", assets);
            IoUtil.writeAtomic(dir.resolve(id + ".json"), Json.write(tpl).getBytes(StandardCharsets.UTF_8));
            ObjectNode res = Json.obj("ok", true, "id", id);
            if (skipped > 0) res.put("warning", "有 " + skipped + " 张图片超过模板大小限制未内嵌，在其他文章中使用时会显示为缺失占位");
            return Json.write(res);
        } catch (Exception e) {
            Log.error("保存模板失败", e);
            return Json.write(Json.obj("ok", false, "error", e.getMessage()));
        }
    }

    public synchronized String delete(String id) {
        try { return String.valueOf(Files.deleteIfExists(dir.resolve(safeId(id) + ".json"))); }
        catch (Exception e) { return "false"; }
    }

    public synchronized String duplicate(String id) {
        ObjectNode t = readFile(dir.resolve(safeId(id) + ".json"));
        if (t == null) return Json.write(Json.obj("ok", false, "error", "模板不存在"));
        String nid = "t" + Ids.versionId().substring(1, 11);
        t.put("id", nid);
        String nm = t.path("name").asText("模板");
        if (nm.length() > 30) nm = nm.substring(0, 30);
        t.put("name", nm + "（副本）");
        t.put("createdAt", System.currentTimeMillis());
        try {
            IoUtil.writeAtomic(dir.resolve(nid + ".json"), Json.write(t).getBytes(StandardCharsets.UTF_8));
            return Json.write(Json.obj("ok", true, "id", nid));
        } catch (Exception e) { return Json.write(Json.obj("ok", false, "error", e.getMessage())); }
    }

    public String exportTemplate(String id) {
        Path src = dir.resolve(safeId(id) + ".json");
        ObjectNode t = readFile(src);
        if (t == null) return Json.write(Json.obj("ok", false, "error", "模板不存在"));
        return GenesisApp.fx(() -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("导出模板");
            String suggested = String.valueOf(t.path("name").asText("模板")).replaceAll("[\\\\/:*?\"<>|]", "_") + ".gtpl";
            fc.setInitialFileName(suggested.length() > 60 ? suggested.substring(0, 50) + ".gtpl" : suggested);
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("起源图文模板 (*.gtpl)", "*.gtpl"));
            File f = fc.showSaveDialog(GenesisApp.INSTANCE.stage);
            if (f == null) return Json.write(Json.obj("ok", false, "canceled", true));
            try {
                Path target = f.toPath();
                if (!target.getFileName().toString().toLowerCase().endsWith(".gtpl")) target = target.resolveSibling(target.getFileName() + ".gtpl");
                IoUtil.writeAtomic(target, Json.write(t).getBytes(StandardCharsets.UTF_8));
                return Json.write(Json.obj("ok", true, "path", target.toAbsolutePath().toString()));
            } catch (Exception e) { return Json.write(Json.obj("ok", false, "error", e.getMessage())); }
        });
    }

    public String importTemplateDialog() {
        File f = GenesisApp.fx(() -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("导入模板文件");
            fc.getExtensionFilters().addAll(
                    new FileChooser.ExtensionFilter("起源图文模板 (*.gtpl;*.json)", "*.gtpl", "*.json"),
                    new FileChooser.ExtensionFilter("所有文件", "*.*"));
            return fc.showOpenDialog(GenesisApp.INSTANCE.stage);
        });
        if (f == null) return Json.write(Json.obj("ok", false, "canceled", true));
        return importFromFile(f.toPath());
    }

    public synchronized String importFromFile(Path file) {
        try {
            if (Files.size(file) > MAX_TEMPLATE_BYTES) return Json.write(Json.obj("ok", false, "error", "模板文件过大（超过 80MB）"));
            JsonNode t = Json.tree(Files.readString(file, StandardCharsets.UTF_8));
            if (t == null || !t.isObject() || t.get("doc") == null || !t.get("doc").isObject() || t.get("doc").get("chapters") == null) {
                return Json.write(Json.obj("ok", false, "error", "不是有效的起源图文模板文件"));
            }
            ObjectNode tpl = ((ObjectNode) t).deepCopy();
            String id = "t" + Ids.versionId().substring(1, 11);
            tpl.put("format", FORMAT);
            tpl.put("id", id);
            if (!tpl.has("name") || tpl.path("name").asText("").isBlank()) tpl.put("name", "导入的模板");
            tpl.put("category", "我的模板");
            tpl.put("builtin", false);
            tpl.put("createdAt", System.currentTimeMillis());
            IoUtil.writeAtomic(dir.resolve(id + ".json"), Json.write(tpl).getBytes(StandardCharsets.UTF_8));
            return Json.write(Json.obj("ok", true, "id", id, "name", tpl.path("name").asText("")));
        } catch (Exception e) {
            Log.warn("导入模板失败: " + e.getMessage());
            return Json.write(Json.obj("ok", false, "error", "模板文件无法解析：" + e.getMessage()));
        }
    }
}
