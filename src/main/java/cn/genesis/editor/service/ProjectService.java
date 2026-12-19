package cn.genesis.editor.service;

import cn.genesis.editor.GenesisApp;
import cn.genesis.editor.exporter.HtmlAssembler;
import cn.genesis.editor.importer.ImportResult;
import cn.genesis.editor.importer.ImportService;
import cn.genesis.editor.model.ArticleDocument;
import cn.genesis.editor.model.Asset;
import cn.genesis.editor.model.AssetMeta;
import cn.genesis.editor.model.AssetStore;
import cn.genesis.editor.model.ImportReport;
import cn.genesis.editor.model.ProjectManifest;
import cn.genesis.editor.storage.ProjectIO;
import cn.genesis.editor.util.CssSanitizer;
import cn.genesis.editor.util.Ids;
import cn.genesis.editor.util.ImageUtil;
import cn.genesis.editor.util.IoUtil;
import cn.genesis.editor.util.Json;
import cn.genesis.editor.util.Log;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * 工程与文档服务：打开/导入、保存工程、自动保存草稿与崩溃恢复、图片资源管理、网络图片下载。
 * 所有文件写入均为“临时文件 + 原子替换”，保存失败时保留旧版本。
 */
public final class ProjectService {
    private final GenesisApp app;
    private final ProjectIO projectIO = new ProjectIO();
    private final ImportService importService = new ImportService();
    private final SessionRegistry registry = GenesisApp.registry;
    private final Path sessionFile;
    private volatile String lastTabsJson = "";

    public ProjectService(GenesisApp app) {
        this.app = app;
        this.sessionFile = GenesisApp.paths.dataDir.resolve("session.json");
    }

    private static String safeId(String id) { return id == null ? "x" : id.replaceAll("[^a-zA-Z0-9_-]", "_"); }

    private static void copyStore(AssetStore src, AssetStore dst) {
        if (src == null) return;
        for (Asset a : src.all()) dst.put(a);
    }

    private void toast(String msg, boolean bad) {
        GenesisApp.callApi("showToast", msg == null ? "" : msg, bad, bad ? 5200 : 3200);
    }

    private void toast(String msg, boolean bad, int ms) {
        GenesisApp.callApi("showToast", msg == null ? "" : msg, bad, ms);
    }

    // ============================================================
    // 启动与打开
    // ============================================================
    public void startup(List<String> openArgs) {
        Thread t = new Thread(() -> {
            try {
                if (openArgs != null && !openArgs.isEmpty()) {
                    for (String a : openArgs) openPathSync(a, true);
                    return;
                }
                restoreSession();
            } catch (Exception e) { Log.error("启动恢复会话失败", e); }
        }, "genesis-startup");
        t.setDaemon(true);
        t.start();
    }

    public void openPath(String path) {
        GenesisApp.pool.submit(() -> {
            try { openPathSync(path, false); } catch (Exception e) { Log.error("打开失败", e); toast("打开失败：" + e.getMessage(), true); }
        });
    }

    public void openPathSync(String pathStr, boolean startup) {
        try {
            if (pathStr == null || pathStr.isBlank()) return;
            Path p = Path.of(pathStr.trim().replace("\"", ""));
            if (!Files.isRegularFile(p)) { toast("文件不存在：" + pathStr, true); return; }
            String lower = p.getFileName().toString().toLowerCase();
            if (lower.endsWith(".geditor")) { openProject(p, true); return; }
            if (lower.endsWith(".gtpl")) {
                String r = GenesisApp.templates.importFromFile(p);
                JsonNode n = Json.treeOrNull(r);
                if (n != null && n.path("ok").asBoolean(false)) toast("已导入模板：" + n.path("name").asText(""), false);
                else toast("模板导入失败：" + (n != null ? n.path("error").asText("") : ""), true);
                return;
            }
            importGeneric(p);
        } catch (Throwable e) {
            Log.error("打开文件失败: " + pathStr, e);
            toast("打开失败：" + e.getMessage(), true);
        }
    }

    public void openFileDialog() {
        List<File> files = GenesisApp.fx(() -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("打开文章或工程文件");
            File last = lastDirFile();
            if (last != null) fc.setInitialDirectory(last);
            fc.getExtensionFilters().addAll(
                    new FileChooser.ExtensionFilter("支持的格式 (*.geditor;*.html;*.htm;*.zip)", "*.geditor", "*.html", "*.htm", "*.zip"),
                    new FileChooser.ExtensionFilter("起源图文工程文件 (*.geditor)", "*.geditor"),
                    new FileChooser.ExtensionFilter("HTML 文章 (*.html;*.htm)", "*.html", "*.htm"),
                    new FileChooser.ExtensionFilter("HTML + 素材压缩包 (*.zip)", "*.zip"),
                    new FileChooser.ExtensionFilter("所有文件", "*.*"));
            return fc.showOpenMultipleDialog(GenesisApp.INSTANCE.stage);
        });
        if (files == null || files.isEmpty()) return;
        for (File f : files) {
            String p = f.getAbsolutePath();
            GenesisApp.pool.submit(() -> openPathSync(p, false));
        }
    }

    private File lastDirFile() {
        String d = GenesisApp.settings.getString("lastDir", "");
        if (!d.isBlank()) {
            File f = new File(d);
            if (f.isDirectory()) return f;
        }
        return null;
    }

    private void rememberDir(Path p) {
        try {
            Path dir = Files.isDirectory(p) ? p : p.toAbsolutePath().getParent();
            if (dir != null) GenesisApp.settings.set("lastDir", dir.toString());
        } catch (Exception ignored) { }
    }

    /** 通用 HTML / ZIP 导入。 */
    public void importGeneric(Path p) {
        try {
            if (Files.size(p) > 600L * 1024 * 1024) { toast("文件过大（超过 600MB）", true); return; }
            ImportResult res = importService.importFile(p);
            if (res == null || res.report == null) { toast("导入失败：无法解析文件", true); return; }
            if (!res.report.ok || res.doc == null) { toast("导入失败：" + (res.report.error != null ? res.report.error : "文件内容无法识别"), true, 5200); return; }
            ArticleDocument doc = res.doc;
            if (doc.docId == null || doc.docId.isBlank()) doc.docId = Ids.docId();
            DocSession s = registry.getOrCreate(doc.docId);
            copyStore(res.assets, s.store);
            s.sourceType = res.report.mode == null ? "html" : res.report.mode;
            s.title = doc.title == null ? "" : doc.title;
            s.filePath = null;
            ObjectNode meta = Json.obj();
            meta.put("docId", doc.docId);
            meta.putNull("filePath");
            meta.put("fileName", p.getFileName().toString());
            meta.put("sourceType", s.sourceType);
            meta.put("sourceFile", p.toAbsolutePath().toString());
            meta.put("dirty", true);
            meta.put("showReport", true);
            ObjectNode bundle = buildBundle(doc, s, meta, (ObjectNode) Json.tree(Json.write(res.report)), null);
            GenesisApp.callApi("openDoc", Json.write(bundle));
            GenesisApp.settings.addRecent(p, doc.title != null && !doc.title.isBlank() ? doc.title : p.getFileName().toString());
            rememberDir(p);
            Log.info("导入完成: " + p + " 章节=" + res.report.chapters + " 文字=" + res.report.textCount + " 图片=" + res.report.imageCount + " 缺失=" + res.report.missingImages.size());
        } catch (Throwable e) {
            Log.error("导入失败", e);
            toast("导入失败：" + e.getMessage(), true, 5200);
        }
    }

    /** 粘贴的 HTML 源代码导入：同步返回 bundle JSON 给 JS。 */
    public String importHtmlTextToJson(String html, String title) {
        try {
            if (html == null || html.isBlank()) return Json.write(Json.obj("error", "内容为空"));
            if (html.length() > 60_000_000) return Json.write(Json.obj("error", "内容过大"));
            ImportResult res = importService.importHtmlText(html, title == null ? "粘贴的 HTML" : title);
            if (res == null || res.report == null || !res.report.ok || res.doc == null) {
                return Json.write(Json.obj("error", res != null && res.report != null && res.report.error != null ? res.report.error : "无法解析 HTML 内容"));
            }
            ArticleDocument doc = res.doc;
            if (doc.docId == null || doc.docId.isBlank()) doc.docId = Ids.docId();
            DocSession s = registry.getOrCreate(doc.docId);
            copyStore(res.assets, s.store);
            s.sourceType = "paste";
            s.title = doc.title == null ? "" : doc.title;
            ObjectNode meta = Json.obj();
            meta.put("docId", doc.docId);
            meta.putNull("filePath");
            meta.put("fileName", title == null ? "粘贴的 HTML" : title);
            meta.put("sourceType", "paste");
            meta.put("dirty", true);
            meta.put("showReport", true);
            ObjectNode bundle = buildBundle(doc, s, meta, (ObjectNode) Json.tree(Json.write(res.report)), null);
            return Json.write(bundle);
        } catch (Throwable e) {
            Log.error("粘贴导入失败", e);
            return Json.write(Json.obj("error", e.getMessage()));
        }
    }

    public String convertFragment(String html) {
        try { return importService.convertFragmentToJson(html == null ? "" : html); }
        catch (Throwable e) { Log.warn("片段转换失败: " + e.getMessage()); return "{\"nodes\":[]}"; }
    }

    /** 打开 .geditor 工程（如存在更新的自动保存草稿则恢复草稿）。 */
    public void openProject(Path p, boolean allowDraft) throws IOException {
        ProjectIO.LoadedProject lp = projectIO.load(p);
        ArticleDocument doc = lp.doc;
        String docId = doc.docId != null && !doc.docId.isBlank() ? doc.docId : lp.manifest.docId;
        if (docId == null || docId.isBlank()) docId = Ids.docId();
        doc.docId = docId;
        DocSession s = registry.getOrCreate(docId);
        copyStore(lp.assets, s.store);
        s.filePath = p.toAbsolutePath();
        s.title = doc.title == null ? "" : doc.title;
        s.sourceType = "project";
        ProjectManifest mf = lp.manifest != null ? lp.manifest : new ProjectManifest();
        if (mf.createdAt == null) mf.createdAt = Ids.nowIso();
        mf.docId = docId;
        s.manifest = mf;
        boolean recovered = false;
        ObjectNode stateNode = null;
        if (allowDraft) {
            Draft d = loadDraft(docId);
            if (d != null && d.savedAt > Files.getLastModifiedTime(p).toMillis()) {
                for (AssetMeta am : d.assets) {
                    s.draftAssets.add(am.id);
                    if (!s.store.contains(am.id)) {
                        byte[] b = readDraftAsset(docId, am.id);
                        if (b != null) s.store.put(new Asset(am, b));
                    }
                }
                try {
                    ArticleDocument dd = Json.read(Json.write(d.docNode), ArticleDocument.class);
                    dd.docId = docId;
                    if (dd.chapters != null) {
                        doc = dd;
                        recovered = true;
                        if (d.stateNode != null) stateNode = d.stateNode;
                    }
                } catch (Exception e) { Log.warn("草稿文档解析失败: " + e.getMessage()); }
            }
        }
        ObjectNode meta = Json.obj();
        meta.put("docId", docId);
        meta.put("filePath", p.toAbsolutePath().toString());
        meta.put("fileName", p.getFileName().toString());
        meta.put("sourceType", "project");
        meta.put("dirty", recovered);
        meta.put("isRecovery", recovered);
        meta.put("showReport", false);
        ObjectNode bundle = buildBundle(doc, s, meta, null, stateNode);
        GenesisApp.callApi("openDoc", Json.write(bundle));
        if (recovered) GenesisApp.callApi("showToast", "检测到上次未正常退出时自动保存的草稿，已恢复尚未写入工程文件的修改（请按 Ctrl+S 保存）", false, 6000);
        if (!recovered && lp.warnings != null && !lp.warnings.isEmpty()) {
            GenesisApp.callApi("showToast", "工程已打开，但有提示：" + String.join("；", lp.warnings), true, 5200);
        }
        GenesisApp.settings.addRecent(p, doc.title != null && !doc.title.isBlank() ? doc.title : p.getFileName().toString());
        rememberDir(p);
        Log.info("打开工程: " + p + " rec=" + recovered);
    }

    private ObjectNode buildBundle(ArticleDocument doc, DocSession s, ObjectNode meta, ObjectNode report, ObjectNode state) {
        ObjectNode bundle = Json.obj();
        bundle.set("meta", meta);
        bundle.set("doc", Json.tree(Json.write(doc)));
        String css = doc.exportCss == null ? "" : doc.exportCss;
        bundle.put("editorCss", CssSanitizer.scope(css));
        ObjectNode assets = Json.obj();
        for (AssetMeta am : s.store.metas()) assets.set(am.id, Json.tree(Json.write(am)));
        bundle.set("assets", assets);
        if (state == null) state = Json.obj("paperWidth", GenesisApp.settings.getInt("defaultWidth", 390), "scrollY", 0, "mode", "edit");
        bundle.set("state", state);
        if (report != null) bundle.set("report", report);
        return bundle;
    }

    // ============================================================
    // 草稿（自动保存 / 崩溃恢复）
    // ============================================================
    static final class Draft {
        long savedAt;
        JsonNode docNode;
        ObjectNode stateNode;
        List<AssetMeta> assets = new ArrayList<>();
        String title;
        String filePath;
    }

    private Path draftDir(String docId) { return GenesisApp.paths.draftsDir.resolve(safeId(docId)); }
    private Path draftFile(String docId) { return draftDir(docId).resolve("draft.json"); }
    private Path draftAssetFile(String docId, String assetId) { return draftDir(docId).resolve("assets").resolve(safeId(assetId) + ".bin"); }

    public void autosave(String docId, String docJson, String stateJson) {
        DocSession s = registry.get(docId);
        if (s == null) { GenesisApp.callApi("onAutosaveResult", docId, false, "", "文档未打开"); return; }
        GenesisApp.pool.submit(() -> {
            try {
                synchronized (s.lock) {
                    if (registry.get(docId) != s) return; // 已关闭
                    Path dir = draftDir(docId);
                    Files.createDirectories(dir.resolve("assets"));
                    for (Asset a : s.store.all()) {
                        if (!s.draftAssets.contains(a.meta.id)) {
                            IoUtil.writeAtomic(draftAssetFile(docId, a.meta.id), a.data);
                            s.draftAssets.add(a.meta.id);
                        }
                    }
                    ObjectNode draft = Json.obj();
                    draft.put("docId", docId);
                    draft.put("title", s.title);
                    if (s.filePath != null) draft.put("filePath", s.filePath.toString()); else draft.putNull("filePath");
                    long now = System.currentTimeMillis();
                    draft.put("savedAt", now);
                    JsonNode docNode = Json.treeOrNull(docJson);
                    JsonNode stNode = Json.treeOrNull(stateJson);
                    draft.set("doc", docNode != null ? docNode : Json.obj());
                    draft.set("state", stNode != null ? stNode : Json.obj());
                    ArrayNode metas = Json.arr();
                    for (AssetMeta am : s.store.metas()) if (s.draftAssets.contains(am.id)) metas.add(Json.tree(Json.write(am)));
                    draft.set("assets", metas);
                    IoUtil.writeAtomic(draftFile(docId), Json.write(draft).getBytes(StandardCharsets.UTF_8));
                }
                GenesisApp.callApi("onAutosaveResult", docId, true, java.time.LocalTime.now().withNano(0).toString(), "");
            } catch (Throwable e) {
                Log.warn("自动保存失败: " + e.getMessage());
                GenesisApp.callApi("onAutosaveResult", docId, false, "", e.getMessage());
            }
        });
    }

    private Draft loadDraft(String docId) {
        Path f = draftFile(docId);
        if (!Files.exists(f)) return null;
        try {
            JsonNode n = Json.tree(Files.readString(f, StandardCharsets.UTF_8));
            if (n == null || !n.has("doc")) return null;
            Draft d = new Draft();
            d.savedAt = n.path("savedAt").asLong(0);
            d.docNode = n.get("doc");
            d.stateNode = n.get("state") != null && n.get("state").isObject() ? (ObjectNode) n.get("state") : null;
            d.title = n.path("title").asText("");
            d.filePath = n.has("filePath") && !n.get("filePath").isNull() ? n.get("filePath").asText(null) : null;
            if (n.has("assets") && n.get("assets").isArray()) {
                for (JsonNode a : n.get("assets")) {
                    try { d.assets.add(Json.MAPPER.treeToValue(a, AssetMeta.class)); } catch (Exception ignored) { }
                }
            }
            return d;
        } catch (Exception e) { Log.warn("读取草稿失败: " + e.getMessage()); return null; }
    }

    private byte[] readDraftAsset(String docId, String assetId) {
        try { return Files.readAllBytes(draftAssetFile(docId, assetId)); } catch (Exception e) { return null; }
    }

    private void deleteDraft(String docId) {
        Path dir = draftDir(docId);
        if (!Files.exists(dir)) return;
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) { } });
        } catch (Exception ignored) { }
    }

    private void restoreSession() {
        java.util.Set<String> handled = new java.util.HashSet<>();
        try {
            if (Files.exists(sessionFile)) {
                JsonNode n = Json.treeOrNull(Files.readString(sessionFile, StandardCharsets.UTF_8));
                if (n != null && n.has("docs") && n.get("docs").isArray()) {
                    for (JsonNode e : n.get("docs")) {
                        String docId = e.path("docId").asText("");
                        String fp = e.has("filePath") && !e.get("filePath").isNull() ? e.get("filePath").asText(null) : null;
                        boolean done = false;
                        if (docId.isBlank()) continue;
                        if (fp != null && Files.isRegularFile(Path.of(fp))) {
                            try { openProject(Path.of(fp), true); done = true; handled.add(docId); }
                            catch (Exception ex) { Log.warn("恢复工程失败 " + fp + ": " + ex.getMessage()); }
                        }
                        if (!done && Files.exists(draftFile(docId))) { recoverDraftAsDoc(docId); handled.add(docId); }
                    }
                }
            }
            // 扫描草稿目录：覆盖上次异常退出时尚未写入会话列表的文档（崩溃恢复）
            if (Files.isDirectory(GenesisApp.paths.draftsDir)) {
                try (Stream<Path> s = Files.list(GenesisApp.paths.draftsDir)) {
                    List<Path> dirs = s.filter(Files::isDirectory).sorted().toList();
                    for (Path d : dirs) {
                        String docId = d.getFileName().toString();
                        if (handled.contains(docId) || registry.get(docId) != null) continue;
                        Draft dr = loadDraft(docId);
                        if (dr == null) continue;
                        if (dr.filePath != null && Files.isRegularFile(Path.of(dr.filePath)) && Files.getLastModifiedTime(Path.of(dr.filePath)).toMillis() < dr.savedAt) {
                            try { openProject(Path.of(dr.filePath), true); handled.add(docId); continue; }
                            catch (Exception ignored) { }
                        }
                        recoverDraftAsDoc(docId);
                    }
                } catch (Exception ignored) { }
            }
        } catch (Exception e) { Log.warn("恢复会话失败: " + e.getMessage()); }
    }

    private void recoverDraftAsDoc(String docId) {
        Draft d = loadDraft(docId);
        if (d == null) return;
        try {
            ArticleDocument doc = Json.read(Json.write(d.docNode), ArticleDocument.class);
            doc.docId = docId;
            if (doc.chapters == null) doc.chapters = new ArrayList<>();
            DocSession s = registry.getOrCreate(docId);
            for (AssetMeta am : d.assets) {
                s.draftAssets.add(am.id);
                byte[] b = readDraftAsset(docId, am.id);
                if (b != null) s.store.put(new Asset(am, b));
            }
            Path fp = d.filePath != null && Files.isRegularFile(Path.of(d.filePath)) ? Path.of(d.filePath) : null;
            s.filePath = fp;
            s.title = doc.title == null ? "" : doc.title;
            s.sourceType = "recovery";
            ObjectNode meta = Json.obj();
            meta.put("docId", docId);
            if (fp != null) meta.put("filePath", fp.toString()); else meta.putNull("filePath");
            meta.put("fileName", fp != null ? fp.getFileName().toString() : "恢复的文章");
            meta.put("sourceType", "recovery");
            meta.put("dirty", true);
            meta.put("isRecovery", true);
            meta.put("showReport", false);
            ObjectNode bundle = buildBundle(doc, s, meta, null, d.stateNode);
            GenesisApp.callApi("openDoc", Json.write(bundle));
            GenesisApp.callApi("showToast", "已恢复上次未保存的文章草稿", false, 5200);
        } catch (Exception e) { Log.warn("恢复草稿失败: " + e.getMessage()); }
    }

    /** 退出前：清理草稿并写入下次启动要恢复的会话列表（仅已保存为工程文件的文档）。 */
    public void onAppExit() {
        try {
            ArrayNode docs = Json.arr();
            List<DocSession> list = new ArrayList<>(registry.all());
            // 按 JS 侧标签顺序排序（若可用）
            List<String> order = new ArrayList<>();
            JsonNode tabs = Json.treeOrNull(lastTabsJson);
            if (tabs != null && tabs.has("tabs")) tabs.get("tabs").forEach(t -> order.add(t.path("id").asText("")));
            list.sort(Comparator.comparingInt(s -> { int i = order.indexOf(s.docId); return i < 0 ? 999 : i; }));
            for (DocSession s : list) {
                deleteDraft(s.docId);
                if (s.filePath != null && Files.isRegularFile(s.filePath)) {
                    ObjectNode e = Json.obj();
                    e.put("docId", s.docId);
                    e.put("filePath", s.filePath.toString());
                    e.put("title", s.title == null ? "" : s.title);
                    docs.add(e);
                }
            }
            ObjectNode root = Json.obj();
            root.set("docs", docs);
            IoUtil.writeAtomic(sessionFile, Json.write(root).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) { Log.warn("退出清理失败: " + e.getMessage()); }
    }

    public void registerDoc(String docId, String title) {
        if (docId == null || docId.isBlank()) return;
        DocSession s = registry.getOrCreate(docId);
        if (title != null) s.title = title;
    }

    public void closedDoc(String docId) {
        DocSession s = registry.get(docId);
        registry.remove(docId);
        deleteDraft(docId);
        if (s != null) { synchronized (s.lock) { s.draftAssets.clear(); } }
    }

    public void titleChanged(String title, String docId) {
        DocSession s = registry.get(docId);
        if (s != null && title != null) s.title = title;
    }

    public void tabState(String json) {
        lastTabsJson = json == null ? "" : json;
    }

    // ============================================================
    // 保存工程
    // ============================================================
    public static final class SavePayload {
        public String doc; public String html; public String title; public String exportCss; public String name; public String css;
    }

    private SavePayload pullSavePayload(String docId) {
        String script = "(function(){var d=null;(G.App.docs||[]).forEach(function(x){if(x.id===" + GenesisApp.jsStr(docId) + ")d=x;});if(!d)return null;" +
                "return JSON.stringify({doc:G.Model.serialize(d),html:G.Render.writeArticle(d),title:d.title||'',exportCss:d.exportCss||'',css:d.editorCss||'',name:G.App.shortTitleOf(d)});})()";
        String s = app.js(script);
        if (s == null || s.isBlank() || "null".equals(s)) return null;
        return Json.read(s, SavePayload.class);
    }

    /** JS 调用：保存当前文档。saveAs=true 总是弹出另存为对话框。 */
    public void saveDoc(String docId, boolean saveAs) {
        SavePayload payload = pullSavePayload(docId);
        if (payload == null) { GenesisApp.callApi("onSaveResult", docId, false, "", "文档未找到"); return; }
        DocSession s = registry.get(docId);
        Path target = null;
        if (!saveAs && s != null && s.filePath != null) target = s.filePath;
        if (target == null) {
            final SavePayload pl = payload;
            File f = GenesisApp.fx(() -> {
                FileChooser fc = new FileChooser();
                fc.setTitle("保存工程文件");
                File last = lastDirFile();
                if (last != null) fc.setInitialDirectory(last);
                String n = IoUtil.sanitizeFileName(pl.name == null || pl.name.isBlank() ? "未命名文章" : pl.name);
                fc.setInitialFileName(n.length() > 50 ? n.substring(0, 50) : n);
                fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("起源图文工程文件 (*.geditor)", "*.geditor"));
                return fc.showSaveDialog(GenesisApp.INSTANCE.stage);
            });
            if (f == null) { GenesisApp.callApi("onSaveResult", docId, false, "", ""); return; }
            target = f.toPath();
            if (!target.getFileName().toString().toLowerCase().endsWith(".geditor")) target = target.resolveSibling(target.getFileName() + ".geditor");
        }
        final Path tgt = target;
        final SavePayload pl = payload;
        GenesisApp.pool.submit(() -> {
            try {
                Path saved = saveDocSync(docId, tgt, pl);
                GenesisApp.callApi("onSaveResult", docId, true, saved.toString(), "");
            } catch (Throwable e) {
                Log.error("保存工程失败", e);
                GenesisApp.callApi("onSaveResult", docId, false, "", e.getMessage() == null ? "保存失败" : e.getMessage());
            }
        });
    }

    /** 同步保存工程（后台线程或自检使用）。 */
    public Path saveDocSync(String docId, Path target, SavePayload payload) throws Exception {
        DocSession s = registry.get(docId);
        if (s == null) throw new IOException("文档未打开");
        ArticleDocument doc = Json.read(payload.doc, ArticleDocument.class);
        doc.docId = docId;
        Path abs = target.toAbsolutePath();
        synchronized (s.lock) {
            String htmlRel = HtmlAssembler.relativize(payload.html, s.store, "assets/");
            byte[] thumb = null;
            try { thumb = ProjectIO.makeThumbnail(doc, s.store); } catch (Exception e) { Log.warn("生成缩略图失败: " + e.getMessage()); }
            ProjectManifest base = s.manifest != null ? s.manifest : new ProjectManifest();
            if (base.createdAt == null) base.createdAt = Ids.nowIso();
            if (base.sourceType == null) base.sourceType = s.sourceType;
            String css = ExportService.finalCss(payload.exportCss);
            projectIO.save(abs, doc, s.store, htmlRel, thumb, base, css);
            base.docId = docId; base.title = doc.title; base.updatedAt = Ids.nowIso(); base.assets = s.store.metas(); base.thumbnail = "preview/thumbnail.png";
            s.manifest = base;
            s.filePath = abs;
            s.title = doc.title == null ? "" : doc.title;
            s.sourceType = "project";
            deleteDraft(docId);
            s.draftAssets.clear();
        }
        GenesisApp.settings.addRecent(abs, doc.title != null && !doc.title.isBlank() ? doc.title : abs.getFileName().toString());
        rememberDir(abs);
        Log.info("保存工程: " + abs + " 资源=" + s.store.size());
        return abs;
    }

    /** 自动化测试辅助：预先指定文档的工程文件路径（避免弹出保存对话框）。 */
    public void setFilePathForTest(String docId, String path) {
        DocSession s = registry.get(docId);
        if (s != null) s.filePath = Path.of(path).toAbsolutePath();
    }

    /** 自动化测试辅助：等待当前所有后台保存/自动保存任务完成（通过检查草稿/文件）。 */
    public DocSession session(String docId) { return registry.get(docId); }

    // ============================================================
    // 图片资源
    // ============================================================
    /** 由字节创建资源（按内容 hash 去重）。 */
    public AssetMeta addAssetFromBytes(DocSession s, byte[] data, String name, String origin, String sourceUrl) throws IOException {
        if (data == null || data.length == 0) throw new IOException("图片内容为空");
        if (data.length > ImageUtil.MAX_IMAGE_BYTES) throw new IOException("图片超过 32MB 大小限制");
        String mime = ImageUtil.sniffMime(data);
        if (mime == null || !ImageUtil.isSupportedMime(mime)) throw new IOException("不支持的图片格式（支持 JPG / PNG / GIF / WebP / BMP）");
        String hash = ImageUtil.sha256Hex(data);
        synchronized (s.lock) {
            String existing = s.store.idByHash(hash);
            if (existing != null && s.store.contains(existing)) {
                AssetMeta em = s.store.meta(existing);
                if (name != null && !name.isBlank() && (em.origName == null || em.origName.isBlank())) em.origName = name;
                return em;
            }
            String id = "a" + hash.substring(0, 12);
            while (s.store.contains(id)) id = id + "x";
            int[] dim = ImageUtil.probe(data);
            AssetMeta m = new AssetMeta();
            m.id = id;
            m.mime = mime;
            m.file = "assets/" + id + "." + ImageUtil.extForMime(mime);
            m.width = dim != null ? dim[0] : 0;
            m.height = dim != null ? dim[1] : 0;
            m.size = data.length;
            m.name = name == null || name.isBlank() ? m.file : name;
            m.origName = m.name;
            m.origin = origin == null ? "file" : origin;
            m.sourceUrl = sourceUrl;
            m.hash = hash;
            s.store.put(new Asset(m, data));
            return m;
        }
    }

    public String addAssetFromDataUrl(String docId, String dataUrl, String name) {
        try {
            DocSession s = registry.get(docId);
            if (s == null || dataUrl == null) return null;
            int comma = dataUrl.indexOf(',');
            if (comma < 0 || !dataUrl.substring(0, comma).toLowerCase().contains("base64")) return null;
            byte[] data = Base64.getMimeDecoder().decode(dataUrl.substring(comma + 1));
            AssetMeta m = addAssetFromBytes(s, data, name == null || name.isBlank() ? "内嵌图片" : name, "dataurl", null);
            return Json.write(m);
        } catch (Throwable e) { Log.warn("从 DataURL 添加资源失败: " + e.getMessage()); return null; }
    }

    public AssetMeta addAssetFromFile(DocSession s, Path f) throws IOException {
        if (!Files.isRegularFile(f)) throw new IOException("文件不存在");
        if (Files.size(f) > ImageUtil.MAX_IMAGE_BYTES) throw new IOException("图片超过 32MB 大小限制");
        byte[] data = Files.readAllBytes(f);
        String nm = f.getFileName().toString();
        return addAssetFromBytes(s, data, nm, "file", null);
    }

    private static AssetMeta newDerived(DocSession s, byte[] data, AssetMeta src, String op) throws IOException {
        String mime = ImageUtil.sniffMime(data);
        if (mime == null) throw new IOException("派生图片格式无效");
        String hash = ImageUtil.sha256Hex(data);
        String existing = s.store.idByHash(hash);
        if (existing != null && s.store.contains(existing)) return s.store.meta(existing);
        String id = "a" + hash.substring(0, 12);
        int guard = 0;
        while (s.store.contains(id) && guard++ < 5) id = "a" + ImageUtil.sha256Hex((hash + guard).getBytes(StandardCharsets.UTF_8)).substring(0, 12);
        int[] dim = ImageUtil.probe(data);
        AssetMeta m = new AssetMeta();
        m.id = id;
        m.mime = mime;
        m.file = "assets/" + id + "." + ImageUtil.extForMime(mime);
        m.width = dim != null ? dim[0] : 0;
        m.height = dim != null ? dim[1] : 0;
        m.size = data.length;
        m.name = src.name;
        m.origName = src.origName != null ? src.origName : src.name;
        m.origin = "derived";
        m.hash = hash;
        m.derivedFrom = src.derivedFrom != null ? src.derivedFrom : src.id;
        m.derivedOp = op;
        s.store.put(new Asset(m, data));
        return m;
    }

    public String cropAsset(String docId, String assetId, double l, double t, double r, double b, int rot, String op) {
        try {
            DocSession s = registry.get(docId);
            if (s == null) return null;
            Asset src = s.store.get(assetId);
            if (src == null) return null;
            byte[] out = ImageUtil.cropRotate(src.data, src.meta.mime, l, t, r, b, rot);
            if (out == null) return null;
            synchronized (s.lock) {
                AssetMeta m = newDerived(s, out, src.meta, op == null ? "crop" : op);
                return Json.write(m);
            }
        } catch (Throwable e) { Log.warn("裁剪失败: " + e.getMessage()); return null; }
    }

    public String compressAsset(String docId, String assetId, double quality) {
        try {
            DocSession s = registry.get(docId);
            if (s == null) return null;
            Asset src = s.store.get(assetId);
            if (src == null) return null;
            quality = Math.max(0.3, Math.min(0.98, quality));
            byte[] out = ImageUtil.recompress(src.data, src.meta.mime, quality, 0);
            synchronized (s.lock) {
                if (out == src.data || java.util.Arrays.equals(out, src.data)) return Json.write(src.meta);
                AssetMeta m = newDerived(s, out, src.meta, "compress;q=" + quality);
                return Json.write(m);
            }
        } catch (Throwable e) { Log.warn("压缩失败: " + e.getMessage()); return null; }
    }

    public String saveImageAsDialog(String docId, String assetId, String suggestedName) {
        DocSession s = registry.get(docId);
        if (s == null) return null;
        Asset src = s.store.get(assetId);
        if (src == null) return Json.write(Json.obj("ok", false, "error", "图片不存在"));
        String ext = ImageUtil.extForMime(src.meta.mime);
        String base = IoUtil.sanitizeFileName(suggestedName == null || suggestedName.isBlank() ? "图片" : suggestedName);
        File f = GenesisApp.fx(() -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("图片另存为");
            File last = lastDirFile();
            if (last != null) fc.setInitialDirectory(last);
            fc.setInitialFileName(base + "." + ext);
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("图片 (*." + ext + ")", "*." + ext));
            return fc.showSaveDialog(GenesisApp.INSTANCE.stage);
        });
        if (f == null) return Json.write(Json.obj("ok", false, "canceled", true));
        try {
            Path p = f.toPath();
            if (!p.getFileName().toString().toLowerCase().endsWith("." + ext)) p = p.resolveSibling(p.getFileName() + "." + ext);
            IoUtil.writeAtomic(p, src.data);
            rememberDir(p);
            return Json.write(Json.obj("ok", true, "path", p.toAbsolutePath().toString()));
        } catch (Exception e) { return Json.write(Json.obj("ok", false, "error", e.getMessage())); }
    }

    public String exportPicturesDialog(String docId, String listJson, String folderName) {
        DocSession s = registry.get(docId);
        if (s == null) return null;
        List<String> pics = new ArrayList<>();
        List<String> alts = new ArrayList<>();
        try {
            JsonNode arr = Json.tree(listJson == null ? "[]" : listJson);
            if (arr.isArray()) for (JsonNode n : arr) { pics.add(n.path("pic").asText("")); alts.add(n.path("alt").asText("")); }
        } catch (Exception ignored) { }
        if (pics.isEmpty()) return Json.write(Json.obj("ok", false, "error", "没有可导出的图片"));
        File dir = GenesisApp.fx(() -> {
            DirectoryChooser dc = new DirectoryChooser();
            dc.setTitle("选择导出文件夹");
            File last = lastDirFile();
            if (last != null) dc.setInitialDirectory(last);
            return dc.showDialog(GenesisApp.INSTANCE.stage);
        });
        if (dir == null) return Json.write(Json.obj("ok", false, "canceled", true));
        try {
            Path out = uniqueDir(dir.toPath(), IoUtil.sanitizeFileName(folderName == null ? "配图" : folderName));
            Files.createDirectories(out);
            int idx = 0;
            for (int i = 0; i < pics.size(); i++) {
                Asset a = s.store.get(pics.get(i));
                if (a == null) continue;
                idx++;
                String ext = ImageUtil.extForMime(a.meta.mime);
                String nm = String.format("%02d_", idx) + IoUtil.sanitizeFileName(alts.get(i) == null || alts.get(i).isBlank() ? a.meta.name : alts.get(i));
                if (nm.length() > 40) nm = nm.substring(0, 40);
                IoUtil.writeAtomic(out.resolve(nm + "." + ext), a.data);
            }
            rememberDir(out);
            return Json.write(Json.obj("ok", true, "path", out.toString(), "count", idx, "message", "已导出 " + idx + " 张图片"));
        } catch (Exception e) { return Json.write(Json.obj("ok", false, "error", e.getMessage())); }
    }

    static Path uniqueDir(Path parent, String name) {
        Path p = parent.resolve(name);
        int i = 1;
        while (Files.exists(p)) p = parent.resolve(name + "_" + (++i));
        return p;
    }

    /** 性能自检辅助：在宿主侧生成一张指定尺寸的测试 JPEG 并加入文档资源表。 */
    public String createPerfAsset(String docId, int width, int height, double quality, int seed) {
        DocSession s = registry.get(docId);
        if (s == null) return null;
        try {
            width = Math.max(64, Math.min(4096, width));
            height = Math.max(64, Math.min(4096, height));
            BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            int[] px = ((java.awt.image.DataBufferInt) img.getRaster().getDataBuffer()).getData();
            long st = seed * 2654435761L + 12345L;
            for (int y = 0; y < height; y++) {
                int row = y * width, gy = (y * 255 / height);
                for (int x = 0; x < width; x++) {
                    st ^= st << 13; st ^= st >>> 7; st ^= st << 17;
                    int rnd = (int) (st & 0xFF);
                    int r = ((x * 255 / width + rnd + seed * 20) & 0xFF);
                    int gg = ((gy + rnd * 3) & 0xFF);
                    int b = (((255 - x * 255 / width) + rnd * 2 + seed * 40) & 0xFF);
                    px[row + x] = (r << 16) | (gg << 8) | b;
                }
            }
            java.awt.Graphics2D g = img.createGraphics();
            g.setColor(java.awt.Color.WHITE);
            g.setFont(new java.awt.Font("Microsoft YaHei", java.awt.Font.BOLD, 48));
            g.drawString("性能测试图片 " + (seed + 1), 40, 80);
            g.dispose();
            byte[] data = ExportRenderer.encode(img, "jpg", quality);
            AssetMeta m = addAssetFromBytes(s, data, "perf-" + seed + ".jpg", "generated", null);
            return Json.write(m);
        } catch (Throwable e) {
            Log.error("生成性能测试图片失败", e);
            return null;
        }
    }

    // ---------------- 对话框选择图片 ----------------
    public void requestImageDialog(String docId, String action, String targetId) {
        DocSession s = registry.get(docId);
        if (s == null) return;
        File f = GenesisApp.fx(() -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("replace".equals(action) ? "选择替换的图片" : "选择图片");
            File last = lastDirFile();
            if (last != null) fc.setInitialDirectory(last);
            imageFilters(fc);
            return fc.showOpenDialog(GenesisApp.INSTANCE.stage);
        });
        if (f == null) return;
        GenesisApp.pool.submit(() -> {
            try {
                AssetMeta m = addAssetFromFile(s, f.toPath());
                rememberDir(f.toPath());
                GenesisApp.callApi("onImageChosen", action == null || action.isBlank() ? "replace" : action, Json.write(m));
            } catch (Exception e) { toast("无法使用该图片：" + e.getMessage(), true); }
        });
    }

    public void requestInsertImagesDialog(String docId, String targetId) {
        DocSession s = registry.get(docId);
        if (s == null) return;
        List<File> files = GenesisApp.fx(() -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("选择要插入的图片（可多选）");
            File last = lastDirFile();
            if (last != null) fc.setInitialDirectory(last);
            imageFilters(fc);
            return fc.showOpenMultipleDialog(GenesisApp.INSTANCE.stage);
        });
        if (files == null || files.isEmpty()) return;
        GenesisApp.pool.submit(() -> {
            ArrayNode arr = Json.arr();
            List<String> errs = new ArrayList<>();
            for (File f : files) {
                try { arr.add(Json.tree(Json.write(addAssetFromFile(s, f.toPath())))); }
                catch (Exception e) { errs.add(f.getName() + "：" + e.getMessage()); }
            }
            if (arr.size() > 0) {
                rememberDir(files.get(0).toPath());
                GenesisApp.callApi("onImagesChosen", "addPic", Json.write(arr));
            }
            if (!errs.isEmpty()) toast("部分图片无法使用：" + String.join("；", errs), true, 5200);
        });
    }

    public void relinkImageDialog(String docId, String nodeId) {
        DocSession s = registry.get(docId);
        if (s == null) return;
        File f = GenesisApp.fx(() -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("重新关联本地图片");
            File last = lastDirFile();
            if (last != null) fc.setInitialDirectory(last);
            imageFilters(fc);
            return fc.showOpenDialog(GenesisApp.INSTANCE.stage);
        });
        if (f == null) return;
        GenesisApp.pool.submit(() -> {
            try {
                AssetMeta m = addAssetFromFile(s, f.toPath());
                rememberDir(f.toPath());
                GenesisApp.callApi("onImageChosen", "relink:" + nodeId, Json.write(m));
            } catch (Exception e) { toast("无法使用该图片：" + e.getMessage(), true); }
        });
    }

    public void pasteImageRequest(String docId, String action, String targetId) {
        DocSession s = registry.get(docId);
        if (s == null) return;
        GenesisApp.pool.submit(() -> {
            try {
                byte[] png = GenesisApp.clipboard.clipboardImagePng();
                if (png == null) { toast("剪贴板中没有图片", true); return; }
                AssetMeta m = addAssetFromBytes(s, png, "剪贴板图片.png", "clipboard", null);
                GenesisApp.callApi("onImageChosen", action == null || action.isBlank() ? "paste" : action, Json.write(m));
            } catch (Exception e) { toast("粘贴图片失败：" + e.getMessage(), true); }
        });
    }

    private static void imageFilters(FileChooser fc) {
        fc.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("图片 (*.jpg;*.jpeg;*.png;*.gif;*.webp;*.bmp)", "*.jpg", "*.jpeg", "*.png", "*.gif", "*.webp", "*.bmp", "*.JPG", "*.JPEG", "*.PNG"),
                new FileChooser.ExtensionFilter("所有文件", "*.*"));
    }

    // ---------------- 网络图片下载并本地化 ----------------
    private static final int MAX_REMOTE_BYTES = 32 * 1024 * 1024;

    public void downloadRemoteImages(String docId, String listJson) {
        DocSession s = registry.get(docId);
        if (s == null) return;
        JsonNode arr = Json.treeOrNull(listJson);
        if (arr == null || !arr.isArray()) return;
        List<String[]> items = new ArrayList<>();
        for (JsonNode n : arr) items.add(new String[]{n.path("nodeId").asText(""), n.path("src").asText("")});
        GenesisApp.callApi("onRemoteStart", docId, items.size());
        GenesisApp.pool.submit(() -> {
            AtomicInteger ok = new AtomicInteger(), fail = new AtomicInteger();
            for (String[] it : items) {
                if (registry.get(docId) != s) break;
                String nodeId = it[0], src = it[1].trim();
                ObjectNode payload = Json.obj();
                try {
                    byte[] data = httpGetImage(src);
                    String name = nameFromUrl(src);
                    AssetMeta m = addAssetFromBytes(s, data, name, "remote", src);
                    payload.put("ok", true);
                    payload.set("meta", Json.tree(Json.write(m)));
                    ok.incrementAndGet();
                } catch (Throwable e) {
                    payload.put("ok", false);
                    payload.put("error", e.getMessage() == null ? "下载失败" : e.getMessage());
                    fail.incrementAndGet();
                }
                GenesisApp.callApi("onRemoteImage", docId, nodeId, Json.write(payload));
            }
            GenesisApp.callApi("onRemoteDone", docId, ok.get(), fail.get());
        });
    }

    private static String nameFromUrl(String src) {
        try {
            String p = new URL(src).getPath();
            String nm = p.substring(p.lastIndexOf('/') + 1);
            return nm.isBlank() ? "网络图片" : nm;
        } catch (Exception e) { return "网络图片"; }
    }

    /** 受限的图片下载：仅 http/https，限制重定向次数、超时与大小，不做任何上传。 */
    private static byte[] httpGetImage(String src) throws IOException {
        URL url;
        try { url = new URL(src); } catch (Exception e) { throw new IOException("图片地址无效"); }
        for (int hop = 0; hop < 6; hop++) {
            String proto = url.getProtocol().toLowerCase();
            if (!proto.equals("http") && !proto.equals("https")) throw new IOException("仅支持 http/https 图片地址");
            HttpURLConnection con = (HttpURLConnection) url.openConnection();
            con.setInstanceFollowRedirects(false);
            con.setConnectTimeout(10000);
            con.setReadTimeout(20000);
            con.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) GenesisEditor/1.0");
            con.setRequestProperty("Accept", "image/webp,image/apng,image/*,*/*;q=0.8");
            try {
                int code = con.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = con.getHeaderField("Location");
                    if (loc == null || loc.isBlank()) throw new IOException("重定向缺少地址");
                    url = new URL(url, loc);
                    continue;
                }
                if (code != 200) throw new IOException("服务器返回 HTTP " + code);
                long len = con.getContentLengthLong();
                if (len > MAX_REMOTE_BYTES) throw new IOException("图片超过 32MB 大小限制");
                try (InputStream in = con.getInputStream()) {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n, total = 0;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        if (total > MAX_REMOTE_BYTES) throw new IOException("图片超过 32MB 大小限制");
                        bo.write(buf, 0, n);
                    }
                    return bo.toByteArray();
                }
            } finally { con.disconnect(); }
        }
        throw new IOException("重定向次数过多");
    }
}
