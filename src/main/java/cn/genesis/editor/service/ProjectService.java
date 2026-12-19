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

    /** 查找当前已在标签中打开、指向该路径的会话（规范化路径相同，或经文件系统确认为同一文件）。 */
    private DocSession ownerOf(Path path) throws IOException {
        Path norm = path.toAbsolutePath().normalize();
        for (DocSession other : registry.all()) {
            Path file = other.filePath;
            if (file != null && (file.toAbsolutePath().normalize().equals(norm)
                    || (Files.exists(file) && Files.exists(norm) && Files.isSameFile(file, norm)))) return other;
        }
        return null;
    }

    private Path ownerMarker(String id) { return GenesisApp.paths.dataDir.resolve("owners").resolve(safeId(id) + ".owner"); }

    /**
     * 工程文件的持久归属标识：复制工程文件会连同内部 docId 一起复制，若直接沿用会让原稿与副本共用草稿与历史版本目录。
     * 在数据目录记录“标识 → 文件路径”的归属标记：同一路径沿用原标识；不同路径（物理副本，或移动/改名后的文件）
     * 得到确定性的 copy-&lt;uuid&gt; 独立标识。标记持久化在磁盘上，应用重启后依然有效。
     */
    private String claimIdentity(String id, Path file) throws IOException {
        String path = file.toAbsolutePath().normalize().toString();
        if (id == null || !id.matches("[a-zA-Z0-9_-]{1,100}")) id = Ids.docId();
        for (int attempt = 0; attempt < 3; attempt++) {
            Path marker = ownerMarker(id);
            if (!Files.exists(marker)) {
                Files.createDirectories(marker.getParent());
                IoUtil.writeAtomic(marker, path.getBytes(StandardCharsets.UTF_8));
                return id;
            }
            String owner = Files.readString(marker, StandardCharsets.UTF_8).trim();
            if (owner.equals(path)) return id;
            id = "copy-" + java.util.UUID.nameUUIDFromBytes((id + "|" + path.toLowerCase(java.util.Locale.ROOT)).getBytes(StandardCharsets.UTF_8));
        }
        throw new IOException("工程标识冲突，请使用新文件名");
    }

    private static boolean samePath(String a, Path b) {
        try { return Path.of(a).toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize()); }
        catch (Exception e) { return false; }
    }

    /** 打开 .geditor 工程（如存在同一文件更新的自动保存草稿则恢复草稿）。 */
    public void openProject(Path p, boolean allowDraft) throws IOException {
        Path abs = p.toAbsolutePath().normalize();
        DocSession opened = ownerOf(abs);
        if (opened != null) {
            // 同一个工程文件已在本进程中打开：直接切换到已有标签，不重新加载（保留尚未保存的修改）
            Log.info("工程已在标签中打开，切换现有标签: " + abs);
            GenesisApp.callApi("activateDoc", opened.docId);
            return;
        }
        ProjectIO.LoadedProject lp = projectIO.load(abs);
        ArticleDocument doc = lp.doc;
        String rawId = doc.docId != null && !doc.docId.isBlank() ? doc.docId : lp.manifest.docId;
        String claimed = claimIdentity(rawId, abs);
        String docId = claimed;
        if (registry.get(docId) != null) {
            // 归属标记被清理等极端情况：绝不覆盖已打开的会话，分配独立运行时文档 id
            do { docId = Ids.docId(); } while (registry.get(docId) != null);
        }
        if (!claimed.equals(rawId)) Log.info("检测到工程副本或移动后的文件（原 id=" + rawId + "），使用独立标识 id=" + docId + " : " + abs);
        doc.docId = docId;
        DocSession s = registry.getOrCreate(docId);
        s.fileId = claimed;
        copyStore(lp.assets, s.store);
        s.filePath = abs;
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
            // 只恢复明确属于当前文件、且不早于工程文件修改时间的草稿（避免把别的副本/旧文件的草稿恢复进来）
            if (d != null && d.filePath != null && samePath(d.filePath, abs)
                    && d.savedAt >= Files.getLastModifiedTime(abs).toMillis()) {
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
        meta.put("filePath", abs.toString());
        meta.put("fileName", abs.getFileName().toString());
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
        GenesisApp.settings.addRecent(abs, doc.title != null && !doc.title.isBlank() ? doc.title : abs.getFileName().toString());
        rememberDir(abs);
        Log.info("打开工程: " + abs + " rec=" + recovered);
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

    public void autosave(String docId, String docJson, String stateJson, String requestId) {
        DocSession s = registry.get(docId);
        if (s == null) { GenesisApp.callApi("onAutosaveResult", docId, false, "", "文档未打开", requestId); return; }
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
                    if (s.filePath != null) draft.put("filePath", s.filePath.toAbsolutePath().normalize().toString()); else draft.putNull("filePath");
                    long now = System.currentTimeMillis();
                    draft.put("savedAt", now);
                    JsonNode docNode = Json.treeOrNull(docJson);
                    if (docNode == null || !docNode.path("chapters").isArray())
                        throw new IOException("草稿内容无效，已保留上次草稿");
                    JsonNode stNode = Json.treeOrNull(stateJson);
                    draft.set("doc", docNode);
                    draft.set("state", stNode != null ? stNode : Json.obj());
                    ArrayNode metas = Json.arr();
                    for (AssetMeta am : s.store.metas()) if (s.draftAssets.contains(am.id)) metas.add(Json.tree(Json.write(am)));
                    draft.set("assets", metas);
                    IoUtil.writeAtomic(draftFile(docId), Json.write(draft).getBytes(StandardCharsets.UTF_8));
                }
                GenesisApp.callApi("onAutosaveResult", docId, true, java.time.LocalTime.now().withNano(0).toString(), "", requestId);
            } catch (Throwable e) {
                Log.warn("自动保存失败: " + e.getMessage());
                GenesisApp.callApi("onAutosaveResult", docId, false, "", e.getMessage(), requestId);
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

    /** 兼容旧调用：放弃草稿地退出。 */
    public void onAppExit() { onAppExit(false); }

    /**
     * 退出前写入下次启动要恢复的会话列表。
     * keepDrafts=false：「放弃修改并退出 / 保存后退出」——清理所有草稿，只记录已保存的工程文件；
     * keepDrafts=true：「保留草稿并退出」——保留草稿（含未保存为工程的新文章及其图片），并在会话列表中记录所有打开的文档，
     *                  下次启动时 openProject 会用属于同一文件且较新的草稿覆盖工程内容，无工程文件的草稿直接恢复为文章。
     * 会话文件写入失败时抛出异常（调用方据此取消退出），且此时不会清理任何草稿。
     */
    public void onAppExit(boolean keepDrafts) {
        try {
            ArrayNode docs = Json.arr();
            List<DocSession> list = new ArrayList<>(registry.all());
            // 按 JS 侧标签顺序排序（若可用）
            List<String> order = new ArrayList<>();
            JsonNode tabs = Json.treeOrNull(lastTabsJson);
            if (tabs != null && tabs.has("tabs")) tabs.get("tabs").forEach(t -> order.add(t.path("id").asText("")));
            list.sort(Comparator.comparingInt(s -> { int i = order.indexOf(s.docId); return i < 0 ? 999 : i; }));
            for (DocSession s : list) {
                boolean savedProject = s.filePath != null && Files.isRegularFile(s.filePath);
                if (!keepDrafts && !savedProject) continue;
                if (keepDrafts && !savedProject && !Files.exists(draftFile(s.docId))) continue; // 无草稿且未保存的空文档不恢复
                ObjectNode e = Json.obj();
                e.put("docId", s.docId);
                if (savedProject) e.put("filePath", s.filePath.toString()); else e.putNull("filePath");
                e.put("title", s.title == null ? "" : s.title);
                docs.add(e);
            }
            ObjectNode root = Json.obj();
            root.set("docs", docs);
            root.put("keepDrafts", keepDrafts);
            IoUtil.writeAtomic(sessionFile, Json.write(root).getBytes(StandardCharsets.UTF_8));
            if (!keepDrafts) {
                for (DocSession s : list) { synchronized (s.lock) { deleteDraft(s.docId); } }
            }
        } catch (Exception e) {
            Log.warn("保存退出会话失败: " + e.getMessage());
            throw new IllegalStateException("保存退出会话失败", e);
        }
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

    /** JS 调用：保存当前文档。saveAs=true 总是弹出另存为对话框。requestId 在 onSaveResult 中原样带回。 */
    public void saveDoc(String docId, boolean saveAs, String requestId) {
        SavePayload payload = pullSavePayload(docId);
        if (payload == null) { GenesisApp.callApi("onSaveResult", docId, false, "", "文档未找到", requestId); return; }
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
            if (f == null) { GenesisApp.callApi("onSaveResult", docId, false, "", "", requestId); return; }
            target = f.toPath();
            if (!target.getFileName().toString().toLowerCase().endsWith(".geditor")) target = target.resolveSibling(target.getFileName() + ".geditor");
        }
        final Path tgt = target;
        final SavePayload pl = payload;
        GenesisApp.pool.submit(() -> {
            try {
                Path saved = saveDocSync(docId, tgt, pl);
                GenesisApp.callApi("onSaveResult", docId, true, saved.toString(), "", requestId);
            } catch (Throwable e) {
                Log.error("保存工程失败", e);
                GenesisApp.callApi("onSaveResult", docId, false, "", e.getMessage() == null ? "保存失败" : e.getMessage(), requestId);
            }
        });
    }

    /** 同步保存工程（后台线程或自检使用）。 */
    public synchronized Path saveDocSync(String docId, Path target, SavePayload payload) throws Exception {
        DocSession s = registry.get(docId);
        if (s == null) throw new IOException("文档未打开");
        ArticleDocument doc = Json.read(payload.doc, ArticleDocument.class);
        Path abs = target.toAbsolutePath().normalize();
        DocSession owner = ownerOf(abs);
        if (owner != null && owner != s) throw new IOException("目标工程正在另一个标签中编辑，请另选文件名");
        boolean sameFile = s.filePath != null && s.filePath.toAbsolutePath().normalize().equals(abs);
        String fileId;
        if (s.fileId != null && sameFile) {
            fileId = s.fileId;                                    // 普通保存：沿用该文件已绑定的归属标识
        } else if (s.filePath != null && !sameFile) {
            // 另存为到新文件：为新文件分叉出独立标识，原文件保留自己的标识、草稿与历史版本
            String nid = Ids.docId();
            while (registry.get(nid) != null) nid = Ids.docId();
            fileId = claimIdentity(nid, abs);
        } else {
            fileId = claimIdentity(docId, abs);                   // 首次保存：把当前文档标识绑定到目标文件
        }
        doc.docId = fileId;
        synchronized (s.lock) {
            String htmlRel = HtmlAssembler.relativize(payload.html, s.store, "assets/");
            byte[] thumb = null;
            try { thumb = ProjectIO.makeThumbnail(doc, s.store); } catch (Exception e) { Log.warn("生成缩略图失败: " + e.getMessage()); }
            ProjectManifest base = s.manifest != null ? s.manifest : new ProjectManifest();
            if (base.createdAt == null) base.createdAt = Ids.nowIso();
            if (base.sourceType == null) base.sourceType = s.sourceType;
            String css = ExportService.finalCss(payload.exportCss);
            projectIO.save(abs, doc, s.store, htmlRel, thumb, base, css);
            base.docId = fileId; base.title = doc.title; base.updatedAt = Ids.nowIso(); base.assets = s.store.metas(); base.thumbnail = "preview/thumbnail.png";
            s.manifest = base;
            s.filePath = abs;
            s.fileId = fileId;
            s.title = doc.title == null ? "" : doc.title;
            s.sourceType = "project";
            deleteDraft(docId);
            s.draftAssets.clear();
        }
        GenesisApp.settings.addRecent(abs, doc.title != null && !doc.title.isBlank() ? doc.title : abs.getFileName().toString());
        rememberDir(abs);
        Log.info("保存工程: " + abs + " 资源=" + s.store.size() + " 文件标识=" + fileId);
        return abs;
    }

    /** 自动化测试辅助：用当前文档内容同步保存到指定路径（不弹对话框），返回 {ok, path, docId} 或 {ok:false, error}。 */
    public String saveCopyForTest(String docId, String targetPath) {
        SavePayload payload = pullSavePayload(docId);
        if (payload == null) return Json.write(Json.obj("ok", false, "error", "文档未找到"));
        try {
            Path saved = saveDocSync(docId, Path.of(targetPath), payload);
            String fid = "";
            try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(saved.toFile())) {
                JsonNode dj = Json.tree(new String(z.getInputStream(z.getEntry("document.json")).readAllBytes(), StandardCharsets.UTF_8));
                fid = dj.path("docId").asText("");
            }
            return Json.write(Json.obj("ok", true, "path", saved.toString(), "docId", fid));
        } catch (Exception e) {
            return Json.write(Json.obj("ok", false, "error", e.getMessage() == null ? "保存失败" : e.getMessage()));
        }
    }

    /** 自动化测试辅助：预先指定文档的工程文件路径（避免弹出保存对话框）。 */
    public void setFilePathForTest(String docId, String path) {
        DocSession s = registry.get(docId);
        if (s != null) s.filePath = Path.of(path).toAbsolutePath();
    }

    /** 自动化测试辅助：把指定资源的字节替换为无效数据（保留元数据），用于验证导出时的损坏图片报错路径。 */
    public String testBreakAsset(String docId, String assetId) {
        if (GenesisApp.INSTANCE == null || !GenesisApp.INSTANCE.testMode) return "NO:testMode";
        DocSession s = registry.get(docId);
        if (s == null) return "NO:noSession";
        Asset a = s.store.get(assetId);
        if (a == null) return "NO:noAsset:" + s.store.all().stream().map(x -> x.meta.id).toList();
        s.store.put(new Asset(a.meta, new byte[]{0, 1, 2, 3, 4, 5, 6, 7}));
        synchronized (s.thumbCache) { s.thumbCache.remove(assetId); }
        return "OK";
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
        if ("image/bmp".equals(mime)) {
            // BMP 浏览器/WebView 不能直接显示：导入时解码并无损转换为 PNG，使 BMP 真正可用
            try {
                BufferedImage bi = ImageUtil.decode(data);
                if (bi == null) throw new IOException("BMP 解码失败");
                ByteArrayOutputStream png = new ByteArrayOutputStream();
                javax.imageio.ImageIO.write(bi, "png", png);
                data = png.toByteArray();
                mime = "image/png";
                if (name != null && name.toLowerCase().endsWith(".bmp")) name = name.substring(0, name.length() - 4) + ".png";
            } catch (IOException ioe) { throw ioe; } catch (Exception e) { throw new IOException("BMP 转换失败：" + e.getMessage()); }
        }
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

    // ============================================================
    // 分享副本（工程瘦身）：只包含正文实际引用的图片，移除已删除/仅历史版本引用的图片并清除来源地址
    // ============================================================
    private static void collectRefPics(JsonNode node, java.util.Set<String> out) {
        if (node == null) return;
        if (node.isObject()) {
            if (node.has("pic") && node.get("pic").isTextual()) out.add(node.get("pic").asText());
            if (node.has("origPic") && node.get("origPic").isTextual()) out.add(node.get("origPic").asText());
            // 文档根节点的图片位于 chapters 数组及其嵌套 kids 中，需遍历所有字段
            for (JsonNode v : node) collectRefPics(v, out);
        } else if (node.isArray()) {
            for (JsonNode k : node) collectRefPics(k, out);
        }
    }

    /** JS 调用：选择保存位置后后台生成分享副本，完成后 api.onExportDone 回调。 */
    public void exportSlimCopy(String docId) {
        SavePayload payload = pullSavePayload(docId);
        if (payload == null) { GenesisApp.callApi("onExportDone", Json.write(Json.obj("ok", false, "error", "文档未找到"))); return; }
        DocSession s = registry.get(docId);
        if (s == null) { GenesisApp.callApi("onExportDone", Json.write(Json.obj("ok", false, "error", "文档未打开"))); return; }
        File f = GenesisApp.fx(() -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("导出分享副本（仅含正文使用的图片）");
            File last = lastDirFile();
            if (last != null) fc.setInitialDirectory(last);
            String n = IoUtil.sanitizeFileName(payload.name == null || payload.name.isBlank() ? "文章" : payload.name);
            if (n.length() > 40) n = n.substring(0, 40);
            fc.setInitialFileName(n + "_分享版");
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("起源图文工程文件 (*.geditor)", "*.geditor"));
            return fc.showSaveDialog(GenesisApp.INSTANCE.stage);
        });
        if (f == null) return;
        Path target = f.toPath();
        if (!target.getFileName().toString().toLowerCase().endsWith(".geditor")) target = target.resolveSibling(target.getFileName() + ".geditor");
        final Path tgt = target;
        GenesisApp.pool.submit(() -> {
            try {
                String r = coreSlimCopy(s, payload, tgt);
                GenesisApp.callApi("onExportDone", r);
            } catch (Throwable e) {
                Log.error("导出分享副本失败", e);
                GenesisApp.callApi("onExportDone", Json.write(Json.obj("ok", false, "error", e.getMessage() == null ? "导出失败" : e.getMessage())));
            }
        });
    }

    /** 自检 / 自动化：直接生成分享副本（同步）。 */
    public String slimCopyTo(String docId, Path target) throws Exception {
        SavePayload payload = pullSavePayload(docId);
        DocSession s = registry.get(docId);
        if (payload == null || s == null) return Json.write(Json.obj("ok", false, "error", "文档未打开"));
        return coreSlimCopy(s, payload, target);
    }

    private String coreSlimCopy(DocSession s, SavePayload payload, Path target) {
        try {
            ArticleDocument doc = Json.read(payload.doc, ArticleDocument.class);
            doc.docId = s.docId;
            synchronized (s.lock) {
                java.util.Set<String> refs = new java.util.HashSet<>();
                collectRefPics(Json.tree(payload.doc), refs);
                // 沿派生链向上保留原图（裁剪/压缩后的 origPic 已在 refs 中，这里再兜底 derivedFrom 链）
                java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>(refs);
                while (!queue.isEmpty()) {
                    String id = queue.poll();
                    Asset a = s.store.get(id);
                    if (a != null && a.meta.derivedFrom != null && refs.add(a.meta.derivedFrom)) queue.add(a.meta.derivedFrom);
                }
                AssetStore slim = new AssetStore();
                long keptBytes = 0, droppedBytes = 0;
                int kept = 0, dropped = 0;
                for (Asset a : s.store.all()) {
                    if (refs.contains(a.meta.id)) {
                        AssetMeta cm = a.meta.copy();
                        cm.sourceUrl = null;          // 分享副本不保留外部来源地址
                        slim.put(new Asset(cm, a.data));
                        keptBytes += a.data.length;
                        kept++;
                    } else {
                        droppedBytes += a.data.length;
                        dropped++;
                    }
                }
                String htmlRel = HtmlAssembler.relativize(payload.html, slim, "assets/");
                byte[] thumb = null;
                try { thumb = ProjectIO.makeThumbnail(doc, slim); } catch (Exception ignored) { }
                ProjectManifest mf = new ProjectManifest();
                mf.createdAt = Ids.nowIso();
                mf.sourceType = "share";
                mf.docId = s.docId;
                mf.title = doc.title;
                projectIO.save(target, doc, slim, htmlRel, thumb, mf, ExportService.finalCss(payload.exportCss));
                rememberDir(target);
                ObjectNode res = Json.obj("ok", true, "path", target.toAbsolutePath().toString());
                res.put("message", "已导出分享副本（保留 " + kept + " 张正文使用的图片，移除 " + dropped + " 张未使用/仅历史版本引用的图片，约减少 " + IoUtil.formatSize(droppedBytes) + "）");
                var det = res.putArray("details");
                det.add("分享副本不含历史版本与被删除的图片资源；原工程文件与历史版本保持不变");
                det.add("副本大小约 " + IoUtil.formatSize(keptBytes));
                Log.info("导出分享副本: " + target + " kept=" + kept + " dropped=" + dropped);
                return Json.write(res);
            }
        } catch (Throwable e) {
            Log.error("导出分享副本失败", e);
            return Json.write(Json.obj("ok", false, "error", e.getMessage()));
        }
    }

    // ---------------- 对话框选择图片（带任务票据 job；无论成功失败最终都回调 onImageEnd） ----------------
    private void submitImageJob(String docId, String job, Runnable action) {
        GenesisApp.pool.submit(() -> {
            try { action.run(); }
            catch (RuntimeException e) { Log.error("图片处理失败", e); toast("图片处理失败，请重试", true); }
            finally { GenesisApp.callApi("onImageEnd", docId, job); }
        });
    }

    public boolean requestImageDialog(String docId, String action, String targetId, String job) {
        DocSession s = registry.get(docId);
        if (s == null) return false;
        File f = GenesisApp.fx(() -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("replace".equals(action) ? "选择替换的图片" : "选择图片");
            File last = lastDirFile();
            if (last != null) fc.setInitialDirectory(last);
            imageFilters(fc);
            return fc.showOpenDialog(GenesisApp.INSTANCE.stage);
        });
        if (f == null) return false;
        final String tgt = targetId == null ? "" : targetId;
        submitImageJob(docId, job, () -> {
            try {
                AssetMeta m = addAssetFromFile(s, f.toPath());
                rememberDir(f.toPath());
                GenesisApp.callApi("onImageChosen", docId, action == null || action.isBlank() ? "replace" : action, Json.write(m), tgt, job);
            } catch (Exception e) { toast("无法使用该图片：" + e.getMessage(), true); }
        });
        return true;
    }

    public boolean requestInsertImagesDialog(String docId, String targetId, String job) {
        DocSession s = registry.get(docId);
        if (s == null) return false;
        List<File> files = GenesisApp.fx(() -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("选择要插入的图片（可多选）");
            File last = lastDirFile();
            if (last != null) fc.setInitialDirectory(last);
            imageFilters(fc);
            return fc.showOpenMultipleDialog(GenesisApp.INSTANCE.stage);
        });
        if (files == null || files.isEmpty()) return false;
        final String tgt = targetId == null ? "" : targetId;
        submitImageJob(docId, job, () -> {
            ArrayNode arr = Json.arr();
            List<String> errs = new ArrayList<>();
            for (File f : files) {
                try { arr.add(Json.tree(Json.write(addAssetFromFile(s, f.toPath())))); }
                catch (Exception e) { errs.add(f.getName() + "：" + e.getMessage()); }
            }
            if (arr.size() > 0) {
                rememberDir(files.get(0).toPath());
                GenesisApp.callApi("onImagesChosen", docId, "addPic", Json.write(arr), tgt, job);
            }
            if (!errs.isEmpty()) toast("部分图片无法使用：" + String.join("；", errs), true, 5200);
        });
        return true;
    }

    public boolean relinkImageDialog(String docId, String nodeId, String job) {
        DocSession s = registry.get(docId);
        if (s == null) return false;
        File f = GenesisApp.fx(() -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("重新关联本地图片");
            File last = lastDirFile();
            if (last != null) fc.setInitialDirectory(last);
            imageFilters(fc);
            return fc.showOpenDialog(GenesisApp.INSTANCE.stage);
        });
        if (f == null) return false;
        final String nid = nodeId == null ? "" : nodeId;
        submitImageJob(docId, job, () -> {
            try {
                AssetMeta m = addAssetFromFile(s, f.toPath());
                rememberDir(f.toPath());
                GenesisApp.callApi("onImageChosen", docId, "relink:" + nid, Json.write(m), nid, job);
            } catch (Exception e) { toast("无法使用该图片：" + e.getMessage(), true); }
        });
        return true;
    }

    public boolean pasteImageRequest(String docId, String action, String targetId, String job) {
        DocSession s = registry.get(docId);
        if (s == null) return false;
        final String tgt = targetId == null ? "" : targetId;
        submitImageJob(docId, job, () -> {
            try {
                byte[] png = GenesisApp.clipboard.clipboardImagePng();
                if (png == null) { toast("剪贴板中没有图片", true); return; }
                AssetMeta m = addAssetFromBytes(s, png, "剪贴板图片.png", "clipboard", null);
                GenesisApp.callApi("onImageChosen", docId, action == null || action.isBlank() ? "paste" : action, Json.write(m), tgt, job);
            } catch (Exception e) { toast("粘贴图片失败：" + e.getMessage(), true); }
        });
        return true;
    }

    private static void imageFilters(FileChooser fc) {
        fc.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("图片 (*.jpg;*.jpeg;*.png;*.gif;*.webp;*.bmp)", "*.jpg", "*.jpeg", "*.png", "*.gif", "*.webp", "*.bmp", "*.JPG", "*.JPEG", "*.PNG"),
                new FileChooser.ExtensionFilter("所有文件", "*.*"));
    }

    // ---------------- 网络图片下载并本地化 ----------------
    private static final int MAX_REMOTE_BYTES = 32 * 1024 * 1024;

    public boolean downloadRemoteImages(String docId, String listJson, String job) {
        DocSession s = registry.get(docId);
        if (s == null) return false;
        JsonNode arr = Json.treeOrNull(listJson);
        if (arr == null || !arr.isArray()) return false;
        List<String[]> items = new ArrayList<>();
        for (JsonNode n : arr) items.add(new String[]{n.path("nodeId").asText(""), n.path("src").asText("")});
        GenesisApp.callApi("onRemoteStart", docId, items.size());
        submitImageJob(docId, job, () -> {
            AtomicInteger ok = new AtomicInteger(), fail = new AtomicInteger();
            for (String[] it : items) {
                if (registry.get(docId) != s) break;
                String nodeId = it[0], rawSrc = it[1], src = rawSrc.trim();
                ObjectNode payload = Json.obj();
                boolean success = false;
                try {
                    byte[] data = httpGetImage(src);
                    String name = nameFromUrl(src);
                    AssetMeta m = addAssetFromBytes(s, data, name, "remote", src);
                    payload.put("ok", true);
                    payload.set("meta", Json.tree(Json.write(m)));
                    success = true;
                } catch (Throwable e) {
                    payload.put("ok", false);
                    payload.put("error", e.getMessage() == null ? "下载失败" : e.getMessage());
                }
                if (success) ok.incrementAndGet(); else fail.incrementAndGet();
                GenesisApp.callApi("onRemoteImage", docId, nodeId, Json.write(payload), job, rawSrc);
            }
            GenesisApp.callApi("onRemoteDone", docId, ok.get(), fail.get());
        });
        return true;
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
