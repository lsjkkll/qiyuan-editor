package cn.genesis.editor.bridge;

import cn.genesis.editor.GenesisApp;
import cn.genesis.editor.service.ExportService;
import cn.genesis.editor.service.HistoryService;
import cn.genesis.editor.service.LibraryService;
import cn.genesis.editor.service.ProjectService;
import cn.genesis.editor.service.SettingsService;
import cn.genesis.editor.service.TableFileService;
import cn.genesis.editor.service.TemplateService;
import cn.genesis.editor.util.Json;
import cn.genesis.editor.util.Log;
import com.fasterxml.jackson.databind.JsonNode;

import java.awt.Desktop;
import java.io.File;

/**
 * JS → Java 桥接对象（以 window.__host 注入页面）。
 * 页面只能调用这里公开的方法；文章内容从不直接访问文件系统或网络。
 */
public final class EditorBridge {
    private final GenesisApp app;
    private final ProjectService projects;
    private final ExportService exports;
    private final HistoryService history;
    private final LibraryService library;
    private final TemplateService templates;
    private final SettingsService settings;
    private final TableFileService tables;

    public EditorBridge(GenesisApp app) {
        this.app = app;
        this.projects = GenesisApp.projects;
        this.exports = GenesisApp.exports;
        this.history = GenesisApp.history;
        this.library = GenesisApp.library;
        this.templates = GenesisApp.templates;
        this.settings = GenesisApp.settings;
        this.tables = GenesisApp.tables;
    }

    // ---------------- 生命周期与状态 ----------------
    public void ready() { Log.info("页面脚本就绪"); }
    public void log(String level, String msg) { Log.info("[js " + (level == null ? "info" : level) + "] " + msg); }
    public void docDirty(String docId, String kind) { }
    public void previewSync(String json) { }
    public void titleChanged(String title, String docId) { projects.titleChanged(title, docId); }
    public void tabState(String json) { projects.tabState(json); }
    public void closedDoc(String docId) { projects.closedDoc(docId); }
    public void registerDoc(String docId, String title) { projects.registerDoc(docId, title); }
    public void closeWindow() { GenesisApp.INSTANCE.confirmExit(); }
    public void confirmExit() { GenesisApp.INSTANCE.confirmExit(false); }
    /** 保留草稿并退出：草稿与未保存文章会在下次启动恢复。 */
    public void confirmExitKeepDrafts() { GenesisApp.INSTANCE.confirmExit(true); }
    /** 导出分享副本（仅含正文使用的图片），完成后 api.onExportDone 回调。 */
    public void exportSlimCopy(String docId) { projects.exportSlimCopy(docId); }
    /** 仅自检模式：破坏某个资源的字节，用于验证导出时图片加载失败的报错路径。 */
    public String testBreakAsset(String docId, String assetId) { return projects.testBreakAsset(docId, assetId); }
    /** 是否处于自检/自动化测试模式（页面据此跳过启动时的自动检查更新，避免测试依赖网络与弹窗）。 */
    public boolean isTestMode() { return GenesisApp.INSTANCE != null && GenesisApp.INSTANCE.testMode; }
    /** 检查更新（异步，完成后回调 api.onUpdateInfo）。 */
    public void checkUpdate(boolean manual) { if (GenesisApp.updates != null) GenesisApp.updates.check(manual); }
    /** 在系统默认浏览器中打开链接（仅允许 https 的 GitHub 域名）。 */
    public void openUrl(String url) {
        try {
            if (url == null || url.isBlank()) return;
            java.net.URI uri = java.net.URI.create(url.trim());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
            boolean okHost = host.equals("github.com") || host.endsWith(".github.com") || host.equals("githubusercontent.com") || host.endsWith(".githubusercontent.com");
            if (!"https".equals(scheme) || !okHost) { Log.warn("已阻止打开非 GitHub 链接: " + url); return; }
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) Desktop.getDesktop().browse(uri);
            else Log.warn("当前系统不支持打开浏览器");
        } catch (Exception e) { Log.warn("打开链接失败: " + e.getMessage()); }
    }
    public void toggleFullscreen() {
        GenesisApp.fxRun(() -> {
            var st = GenesisApp.INSTANCE.stage;
            st.setFullScreen(!st.isFullScreen());
        });
    }

    // ---------------- 工程与文件 ----------------
    public void openFileDialog() { projects.openFileDialog(); }
    public void openPath(String path) { projects.openPath(path); }
    /** 请求保存工程；requestId 由页面生成，宿主在 onSaveResult 回调中原样带回，页面据此忽略过期回执。 */
    public boolean saveDoc(String docId, boolean saveAs, String requestId) { projects.saveDoc(docId, Boolean.TRUE.equals(saveAs), requestId); return true; }
    public boolean autosave(String docId, String docJson, String stateJson, String requestId) { projects.autosave(docId, docJson, stateJson, requestId); return true; }
    public String importHtmlText(String html, String title) { return projects.importHtmlTextToJson(html, title); }
    public String convertFragment(String html) { return projects.convertFragment(html); }

    // ---------------- 图片 ----------------
    // 图片请求带任务票据 job：回调原样带回，页面据此校验结果归属并丢弃过期/重复回执；返回 false 表示用户取消（不会再有回调）
    public boolean requestImage(String docId, String action, String targetId, String job) { return projects.requestImageDialog(docId, action, targetId, job); }
    public boolean requestInsertImages(String docId, String targetId, String job) { return projects.requestInsertImagesDialog(docId, targetId, job); }
    public boolean pasteImageRequest(String docId, String action, String targetId, String job) { return projects.pasteImageRequest(docId, action, targetId, job); }
    public boolean downloadRemoteImages(String docId, String listJson, String job) { return projects.downloadRemoteImages(docId, listJson, job); }
    public boolean relinkImage(String docId, String nodeId, String job) { return projects.relinkImageDialog(docId, nodeId, job); }
    public String saveImageAs(String docId, String assetId, String suggestedName) { return projects.saveImageAsDialog(docId, assetId, suggestedName); }
    public String exportPictures(String docId, String listJson, String fileName) { return projects.exportPicturesDialog(docId, listJson, fileName); }
    public String cropAsset(String docId, String assetId, double l, double t, double r, double b, double rot, String op) {
        return projects.cropAsset(docId, assetId, l, t, r, b, (int) Math.round(rot), op);
    }
    public String compressAsset(String docId, String assetId, double quality) { return projects.compressAsset(docId, assetId, quality); }
    public String addAssetFromDataUrl(String docId, String dataUrl, String name) { return projects.addAssetFromDataUrl(docId, dataUrl, name); }
    public String createPerfAsset(String docId, double width, double height, double quality, double seed) { return projects.createPerfAsset(docId, (int) width, (int) height, quality, (int) seed); }

    // ---------------- 导出 ----------------
    public void exportSingleHtml(String docId, String articleHtml, String title, String optsJson) {
        exports.exportSingleHtml(docId, articleHtml, title, optsJson);
    }
    public void exportHtmlFolder(String docId, String articleHtml, String title, String css, String optsJson) {
        exports.exportHtmlFolder(docId, articleHtml, title, css, optsJson);
    }
    public void exportPasteKit(String docId, String articleHtml, String title, String plainText) {
        exports.exportPasteKit(docId, articleHtml, title, plainText);
    }
    public void exportLongImage(String docId, String optsJson) { exports.exportLongImage(docId, optsJson); }
    public void exportPdf(String docId, String optsJson) { exports.exportPdf(docId, optsJson); }
    public String copyWechat(String docId, String html, String plain) { return exports.copyWechat(docId, html, plain); }
    public String copyHtmlToClipboard(String html, String plain) { return exports.copyHtmlToClipboard(html, plain); }
    public void copyText(String text) { GenesisApp.clipboard.copyText(text); }

    // ---------------- 历史版本 ----------------
    public String createVersion(String docId, String docJson, String kind, String note) { return history.create(docId, docJson, kind, note); }
    public String listVersions(String docId) { return history.list(docId); }
    public String readVersion(String docId, String versionId) { return history.read(docId, versionId); }
    public String updateVersionNote(String docId, String versionId, String mark, String note) {
        return String.valueOf(history.updateNote(docId, versionId, mark, note));
    }
    public String deleteVersion(String docId, String versionId) { return String.valueOf(history.delete(docId, versionId)); }

    // ---------------- 素材库 ----------------
    public String libraryList() { return library.list(); }
    public String libraryAddImage(String docId, String assetId, String name, String category) { return library.addImage(docId, assetId, name, category); }
    public String libraryAddHtml(String name, String html, String category) { return library.addHtml(name, html, category); }
    public String libraryAddDoc(String docId, String docJson, String name, String category) { return library.addDoc(docId, docJson, name, category); }
    public String libraryRemove(String id) { return library.remove(id); }
    public String libraryGet(String id) { return library.get(id); }
    /** 从素材库插入图片：在文档资源表中复制一份素材图片并返回其元数据 JSON。 */
    public String libraryInsert(String docId, String itemId, String selectedId) {
        try {
            byte[] data = library.imageBytes(itemId);
            if (data == null) return null;
            cn.genesis.editor.service.DocSession s = GenesisApp.registry.get(docId);
            if (s == null) return null;
            String name = "素材图片";
            String full = library.get(itemId);
            if (full != null) {
                JsonNode n = Json.treeOrNull(full);
                if (n != null && n.path("name").isTextual()) name = n.path("name").asText();
            }
            cn.genesis.editor.model.AssetMeta m = projects.addAssetFromBytes(s, data, name, "library", null);
            return Json.write(m);
        } catch (Exception e) { Log.warn("插入素材图片失败: " + e.getMessage()); return null; }
    }

    // ---------------- 模板 ----------------
    public String templateList() { return templates.list(); }
    public String templateGet(String id) { return templates.get(id); }
    public String templateSave(String payloadJson) { return templates.save(payloadJson); }
    public String templateDelete(String id) { return templates.delete(id); }
    public String templateDuplicate(String id) { return templates.duplicate(id); }
    public String templateExport(String id) { return templates.exportTemplate(id); }
    public String templateImport() { return templates.importTemplateDialog(); }
    public String templateCreateBlank(String id) { return templates.get(id); }

    // ---------------- 文本 / 表格文件 ----------------
    public String exportTextFile(String suggestedName, String content, String filterKind) { return exports.exportTextFile(suggestedName, content, filterKind); }
    public String readTextFile(String filterKind) { return exports.readTextFile(filterKind); }
    public String readTableFile() { return tables.readTableDialog(); }

    // ---------------- 其他 ----------------
    public void showItemInFolder(String path) {
        try {
            if (path == null || path.isBlank()) return;
            File f = new File(path);
            File dir = f.isDirectory() ? f : f.getParentFile();
            if (dir != null && dir.isDirectory()) Desktop.getDesktop().open(dir);
        } catch (Exception e) { Log.warn("打开文件夹失败: " + e.getMessage()); }
    }
    public void openFolder(String path) { showItemInFolder(path); }
    public String getSettings() { return settings.jsonWithInfo(GenesisApp.paths.dataDir, GenesisApp.VERSION); }
    public boolean setSettings(String json) { return settings.merge(json); }
    public String getAppInfo() {
        return Json.write(Json.obj("name", "起源图文编辑器", "version", GenesisApp.VERSION, "dataDir", GenesisApp.paths.dataDir.toAbsolutePath().toString(), "platform", System.getProperty("os.name", ""), "buildTime", GenesisApp.BUILD_TIME, "gitCommit", GenesisApp.GIT_COMMIT));
    }
    public String getRecents() { return settings.recentsJson(); }
    public void removeRecent(String path) { settings.removeRecent(path); }
}
