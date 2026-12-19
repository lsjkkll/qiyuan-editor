package cn.genesis.editor.service;

import cn.genesis.editor.GenesisApp;
import cn.genesis.editor.exporter.HtmlAssembler;
import cn.genesis.editor.model.ArticleDocument;
import cn.genesis.editor.model.Asset;
import cn.genesis.editor.model.AssetMeta;
import cn.genesis.editor.util.CssSanitizer;
import cn.genesis.editor.util.ImageUtil;
import cn.genesis.editor.util.IoUtil;
import cn.genesis.editor.util.Json;
import cn.genesis.editor.util.Log;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 导出服务：单文件 HTML、HTML + 素材文件夹、公众号粘贴版（正文 + 编号图片 + 清单）、高清长图 PNG/JPG、PDF、
 * 复制到公众号（富文本剪贴板）以及文本文件导入导出。
 *
 * 所有界面导出入口（除复制到剪贴板外）都在后台线程执行，完成后通过 api.onExportDone 回调，避免大量图片重编码时阻塞界面。
 * core* 同步方法供自检/自动化直接调用，与界面入口共用同一实现。
 */
public final class ExportService {
    private final GenesisApp app;
    private final SessionRegistry registry = GenesisApp.registry;
    private final ExportRenderer renderer = new ExportRenderer();

    public ExportService(GenesisApp app) {
        this.app = app;
    }

    /** 导出 / 工程用的最终 CSS：清洗后的 exportCss + 占位图与基础通用规则。 */
    public static String finalCss(String exportCss) {
        String c = CssSanitizer.sanitize(exportCss == null ? "" : exportCss);
        return c + "\n" + HtmlAssembler.PLACEHOLDER_CSS + "\n";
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

    private static double optDouble(JsonNode o, String k, double def) {
        JsonNode n = o == null ? null : o.get(k);
        return n != null && n.isNumber() ? n.asDouble() : def;
    }

    private static int optInt(JsonNode o, String k, int def) {
        JsonNode n = o == null ? null : o.get(k);
        return n != null && n.isNumber() ? n.asInt() : def;
    }

    private static String optStr(JsonNode o, String k, String def) {
        JsonNode n = o == null ? null : o.get(k);
        return n != null && n.isTextual() && !n.asText().isBlank() ? n.asText() : def;
    }

    private File showSave(String title, String suggestedName, String ext, String filterDesc) {
        return GenesisApp.fx(() -> {
            FileChooser fc = new FileChooser();
            fc.setTitle(title);
            File last = lastDirFile();
            if (last != null) fc.setInitialDirectory(last);
            fc.setInitialFileName(suggestedName);
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(filterDesc + " (*" + ext + ")", "*" + ext));
            return fc.showSaveDialog(GenesisApp.INSTANCE.stage);
        });
    }

    /** 在导出专用后台线程执行任务，结果（JSON 字符串）通过 api.onExportDone 回传页面。 */
    private void runAsync(String tag, java.util.concurrent.Callable<String> task) {
        GenesisApp.exportPool.submit(() -> {
            try {
                String r = task.call();
                GenesisApp.callApi("onExportDone", r == null ? "{}" : r);
            } catch (Throwable e) {
                Log.error(tag + "失败", e);
                GenesisApp.callApi("onExportDone", Json.write(Json.obj("ok", false, "error", e.getMessage() == null ? "导出失败" : e.getMessage())));
            }
        });
    }

    // ============================================================
    // 单文件 HTML
    // ============================================================
    /** JS 调用：后台导出单文件 HTML，完成后 onExportDone 回调。 */
    public void exportSingleHtml(String docId, String articleHtml, String title, String optsJson) {
        DocSession s = registry.get(docId);
        if (s == null) { GenesisApp.callApi("onExportDone", Json.write(Json.obj("ok", false, "error", "文档未打开"))); return; }
        JsonNode o = Json.treeOrNull(optsJson == null ? "{}" : optsJson);
        String name = IoUtil.sanitizeFileName(optStr(o, "fileName", title == null ? "文章" : title));
        File f = showSave("导出单文件 HTML", name + ".html", ".html", "网页文件");
        if (f == null) return; // 用户取消
        Path p = f.toPath();
        if (!p.getFileName().toString().toLowerCase().endsWith(".html")) p = p.resolveSibling(p.getFileName() + ".html");
        final Path tgt = p;
        runAsync("导出单文件 HTML", () -> coreSingleHtml(docId, articleHtml, title, optsJson, tgt));
    }

    /** 单文件 HTML 导出核心（不弹对话框，同步返回结果 JSON）。 */
    public String coreSingleHtml(String docId, String articleHtml, String title, String optsJson, Path target) {
        try {
            DocSession s = registry.get(docId);
            if (s == null) return Json.write(Json.obj("ok", false, "error", "文档未打开"));
            JsonNode o = Json.treeOrNull(optsJson == null ? "{}" : optsJson);
            double quality = optDouble(o, "quality", GenesisApp.settings.getDouble("exportQuality", 0.92));
            int maxSide = optInt(o, "maxSide", 0);
            String css = optStr(o, "css", "");
            HtmlAssembler.InlineResult ir = HtmlAssembler.inlineAssets(articleHtml, s.store, quality, maxSide);
            String html = HtmlAssembler.standalone(ir.html, title, finalCss(css));
            byte[] data = html.getBytes(StandardCharsets.UTF_8);
            IoUtil.writeAtomic(target, data);
            rememberDir(target);
            ObjectNode res = Json.obj("ok", true, "path", target.toAbsolutePath().toString());
            res.put("message", "已导出单文件 HTML（内嵌 " + ir.inlined + " 张图片，共 " + IoUtil.formatSize(data.length) + "）");
            return Json.write(res);
        } catch (Throwable e) {
            Log.error("导出单文件 HTML 失败", e);
            return Json.write(Json.obj("ok", false, "error", e.getMessage()));
        }
    }

    // ============================================================
    // HTML + 素材文件夹
    // ============================================================
    public void exportHtmlFolder(String docId, String articleHtml, String title, String css, String optsJson) {
        if (registry.get(docId) == null) { GenesisApp.callApi("onExportDone", Json.write(Json.obj("ok", false, "error", "文档未打开"))); return; }
        File dir = GenesisApp.fx(() -> {
            DirectoryChooser dc = new DirectoryChooser();
            dc.setTitle("选择导出位置（将在其中创建 HTML 文件夹）");
            File last = lastDirFile();
            if (last != null) dc.setInitialDirectory(last);
            return dc.showDialog(GenesisApp.INSTANCE.stage);
        });
        if (dir == null) return;
        final Path parent = dir.toPath();
        runAsync("导出 HTML 文件夹", () -> coreHtmlFolder(docId, articleHtml, title, css, optsJson, parent));
    }

    /** HTML + 素材文件夹导出核心：在 parentDir 下创建唯一子文件夹。图片文件名按“实际写出的输出格式”建立映射，避免 WebP 等重编码后与引用扩展名不一致。 */
    public String coreHtmlFolder(String docId, String articleHtml, String title, String css, String optsJson, Path parentDir) {
        try {
            DocSession s = registry.get(docId);
            if (s == null) return Json.write(Json.obj("ok", false, "error", "文档未打开"));
            JsonNode o = Json.treeOrNull(optsJson == null ? "{}" : optsJson);
            double quality = optDouble(o, "quality", 0.92);
            int maxSide = optInt(o, "maxSide", 0);
            String name = IoUtil.sanitizeFileName(optStr(o, "fileName", title == null ? "文章" : title));
            Path out = ProjectService.uniqueDir(parentDir, name + "_HTML");
            Path images = out.resolve("images");
            Path styles = out.resolve("styles");
            Files.createDirectories(images);
            Files.createDirectories(styles);
            Matcher m = Pattern.compile("src=\"genesis://asset/([^/\"]+)/([^\"]+)\"").matcher(articleHtml == null ? "" : articleHtml);
            Map<String, String> nameMap = new LinkedHashMap<>();
            int written = 0;
            while (m.find()) {
                String pic = java.net.URLDecoder.decode(m.group(2), StandardCharsets.UTF_8);
                if (nameMap.containsKey(pic)) continue;
                Asset a = s.store.get(pic);
                if (a == null) continue;
                byte[] data = ImageUtil.recompress(a.data, a.meta.mime, quality, maxSide);
                String outMime = ImageUtil.sniffMime(data);
                String ext = ImageUtil.extForMime(outMime != null ? outMime : a.meta.mime);
                String fname = pic + "." + ext;
                IoUtil.writeAtomic(images.resolve(fname), data);
                nameMap.put(pic, fname);
                written++;
            }
            String relHtml = HtmlAssembler.relativize(articleHtml, s.store, "images/", nameMap);
            IoUtil.writeAtomic(styles.resolve("article.css"), finalCss(css).getBytes(StandardCharsets.UTF_8));
            String index = "<!DOCTYPE html>\n<html lang=\"zh-CN\">\n<head>\n<meta charset=\"UTF-8\">\n<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n<title>"
                    + HtmlAssembler.esc(title == null ? "" : title) + "</title>\n<link rel=\"stylesheet\" href=\"styles/article.css\">\n</head>\n<body>\n<main class=\"gen-article\">\n"
                    + relHtml + "\n</main>\n</body>\n</html>\n";
            Path indexFile = out.resolve("index.html");
            IoUtil.writeAtomic(indexFile, index.getBytes(StandardCharsets.UTF_8));
            // 自检：HTML 引用的每张本地图片都必须真实存在
            int missingRefs = 0;
            Matcher chk = Pattern.compile("src=\"images/([^\"]+)\"").matcher(index);
            while (chk.find()) { if (!Files.isRegularFile(images.resolve(chk.group(1)))) missingRefs++; }
            if (missingRefs > 0) throw new IOException("内部校验失败：有 " + missingRefs + " 张图片引用在导出目录中不存在");
            rememberDir(out);
            ObjectNode res = Json.obj("ok", true, "path", indexFile.toAbsolutePath().toString());
            res.put("message", "已导出 HTML + 素材文件夹（" + written + " 张图片）");
            return Json.write(res);
        } catch (Throwable e) {
            Log.error("导出 HTML 文件夹失败", e);
            return Json.write(Json.obj("ok", false, "error", e.getMessage()));
        }
    }

    // ============================================================
    // 公众号粘贴版（正文 + 编号图片 + 清单 + zip）
    // ============================================================
    public void exportPasteKit(String docId, String articleHtml, String title, String plainText) {
        if (registry.get(docId) == null) { GenesisApp.callApi("onExportDone", Json.write(Json.obj("ok", false, "error", "文档未打开"))); return; }
        File dir = GenesisApp.fx(() -> {
            DirectoryChooser dc = new DirectoryChooser();
            dc.setTitle("选择导出位置（将在其中创建公众号粘贴版文件夹与压缩包）");
            File last = lastDirFile();
            if (last != null) dc.setInitialDirectory(last);
            return dc.showDialog(GenesisApp.INSTANCE.stage);
        });
        if (dir == null) return;
        final Path parent = dir.toPath();
        runAsync("导出公众号粘贴版", () -> corePasteKit(docId, articleHtml, title, plainText, parent));
    }

    /** 公众号粘贴版导出核心：在 parentDir 下创建“<标题>_公众号粘贴版”文件夹及同名 zip（两者同时查重，不覆盖已有文件夹或旧 zip）。 */
    public String corePasteKit(String docId, String articleHtml, String title, String plainText, Path parentDir) {
        try {
            DocSession s = registry.get(docId);
            if (s == null) return Json.write(Json.obj("ok", false, "error", "文档未打开"));
            String name = IoUtil.sanitizeFileName(title == null || title.isBlank() ? "文章" : title);
            if (name.length() > 30) name = name.substring(0, 30);
            String baseName = name + "_公众号粘贴版";
            Path out = parentDir.resolve(baseName);
            int seq = 1;
            while (Files.exists(out) || Files.exists(parentDir.resolve(out.getFileName().toString() + ".zip"))) {
                seq++;
                out = parentDir.resolve(baseName + "_" + seq);
            }
            Path zipPath = parentDir.resolve(out.getFileName().toString() + ".zip");
            Path images = out.resolve("图片");
            Files.createDirectories(images);
            Matcher m = Pattern.compile("<img\\b[^>]*>", Pattern.CASE_INSENSITIVE).matcher(articleHtml == null ? "" : articleHtml);
            Pattern srcP = Pattern.compile("src=\"genesis://asset/([^/\"]+)/([^\"]+)\"");
            Pattern altP = Pattern.compile("alt=\"([^\"]*)\"");
            StringBuilder list = new StringBuilder();
            int idx = 0;
            while (m.find()) {
                String tag = m.group();
                Matcher sm = srcP.matcher(tag);
                if (!sm.find()) continue;
                idx++;
                String pic = java.net.URLDecoder.decode(sm.group(2), StandardCharsets.UTF_8);
                String alt = "";
                Matcher am = altP.matcher(tag);
                if (am.find()) alt = am.group(1);
                Asset a = s.store.get(pic);
                String fname = String.format("%02d", idx) + "_" + shortName(alt, a != null ? a.meta.name : "", idx);
                if (a != null) {
                    String ext = ImageUtil.extForMime(a.meta.mime);
                    fname += "." + ext;
                    IoUtil.writeAtomic(images.resolve(fname), a.data);
                    list.append(String.format("%02d", idx)).append(". 图片/").append(fname)
                            .append("   ").append(a.meta.width).append("×").append(a.meta.height).append("  ").append(IoUtil.formatSize(a.data.length))
                            .append(alt.isBlank() ? "" : "   「" + alt + "」").append("\n");
                } else {
                    fname += ".png";
                    list.append(String.format("%02d", idx)).append(". （缺失：").append(alt).append("）\n");
                }
            }
            HtmlAssembler.KitResult kr = HtmlAssembler.placeholderize(articleHtml, s.store);
            String css = readDocCss(docId);
            String pasteHtml = HtmlAssembler.standalone(kr.html, title, finalCss(css));
            HtmlAssembler.InlineResult ir = HtmlAssembler.inlineAssets(articleHtml, s.store, 0.92, 0);
            String previewHtml = HtmlAssembler.standalone(ir.html, title, finalCss(css));
            IoUtil.writeAtomic(out.resolve("粘贴用正文.html"), pasteHtml.getBytes(StandardCharsets.UTF_8));
            IoUtil.writeAtomic(out.resolve("预览（含图片）.html"), previewHtml.getBytes(StandardCharsets.UTF_8));
            if (plainText != null && !plainText.isBlank()) IoUtil.writeAtomic(out.resolve("正文纯文本.txt"), plainText.getBytes(StandardCharsets.UTF_8));
            String now = new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date());
            String check = "《" + (title == null ? "" : title) + "》公众号粘贴版\n导出时间：" + now + "\n图片数量：" + idx + "\n\n" +
                    "使用方法（当公众号编辑器过滤直接粘贴的图片时）：\n" +
                    "1. 用浏览器打开本文件夹中的「粘贴用正文.html」（或本软件中直接「复制到公众号」）。\n" +
                    "2. 在页面中按 Ctrl+A 全选、Ctrl+C 复制，然后到公众号编辑器正文区 Ctrl+V 粘贴。\n" +
                    "3. 正文中会出现蓝色的【图片NN】占位标记，在对应位置删除标记，点击公众号编辑器的「图片」按钮，按下面顺序上传「图片」文件夹中同编号的图片。\n" +
                    "4. 上传后可在公众号中预览检查。\n\n" +
                    "图片顺序清单：\n" + (idx == 0 ? "（本文没有图片）\n" : list.toString());
            IoUtil.writeAtomic(out.resolve("粘贴清单.txt"), check.getBytes(StandardCharsets.UTF_8));
            // 流式压缩到临时文件，成功后再原子替换为正式 zip（失败不会留下半截/损坏的压缩包）
            zipDir(out, zipPath);
            rememberDir(out);
            ObjectNode res = Json.obj("ok", true, "path", out.toAbsolutePath().toString());
            res.put("message", "已导出公众号粘贴版（" + idx + " 张编号图片 + 粘贴用正文 + 清单，同目录另有 .zip 压缩包）");
            return Json.write(res);
        } catch (Throwable e) {
            Log.error("导出公众号粘贴版失败", e);
            return Json.write(Json.obj("ok", false, "error", e.getMessage()));
        }
    }

    private static String shortName(String alt, String assetName, int idx) {
        String s0 = alt != null && !alt.isBlank() ? alt : (assetName != null ? assetName : ("图" + idx));
        s0 = s0.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_").trim();
        if (s0.length() > 16) s0 = s0.substring(0, 16);
        return s0.isEmpty() ? ("图" + idx) : s0;
    }

    private String readDocCss(String docId) {
        String p = app.js("(function(){var d=null;(G.App.docs||[]).forEach(function(x){if(x.id===" + GenesisApp.jsStr(docId) + ")d=x;});return d?(d.exportCss||''):'';})()");
        return p == null ? "" : p;
    }

    /** 流式打包目录：写同目录临时文件，完整关闭后原子移动到目标 zip；任何失败都不会破坏已有 zip。 */
    private static void zipDir(Path dir, Path zipFile) throws IOException {
        Path abs = zipFile.toAbsolutePath();
        Path tmp = abs.resolveSibling(abs.getFileName().toString() + ".tmp-" + Long.toHexString(System.nanoTime()));
        try {
            try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(tmp), StandardCharsets.UTF_8)) {
                List<Path> files = new ArrayList<>();
                try (var stream = Files.walk(dir)) { stream.filter(Files::isRegularFile).sorted().forEach(files::add); }
                String base = dir.getFileName().toString();
                byte[] buf = new byte[65536];
                for (Path f : files) {
                    String rel = dir.relativize(f).toString().replace('\\', '/');
                    zos.putNextEntry(new ZipEntry(base + "/" + rel));
                    try (var in = Files.newInputStream(f)) {
                        int n;
                        while ((n = in.read(buf)) > 0) zos.write(buf, 0, n);
                    }
                    zos.closeEntry();
                }
            }
            try {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try { Files.deleteIfExists(tmp); } catch (IOException ignored) { }
        }
    }

    // ============================================================
    // 复制到公众号 / 剪贴板
    // ============================================================
    public String copyWechat(String docId, String html, String plain) {
        try {
            DocSession s = registry.get(docId);
            if (s == null) return Json.write(Json.obj("ok", false, "error", "文档未打开"));
            double quality = GenesisApp.settings.getDouble("exportQuality", 0.92);
            if (quality <= 0 || quality > 1) quality = quality > 1 ? Math.min(1.0, quality / 100.0) : 1.0;
            HtmlAssembler.InlineResult ir = HtmlAssembler.inlineAssets(html, s.store, quality, 0);
            int missing = HtmlAssembler.countMissing(html == null ? "" : html);
            String r = GenesisApp.clipboard.copyRich(ir.html, plain == null ? "" : plain);
            JsonNode rn = Json.treeOrNull(r);
            if (rn != null && rn.path("ok").asBoolean(false)) {
                ObjectNode res = Json.obj("ok", true, "images", ir.images, "missing", missing);
                return Json.write(res);
            }
            return Json.write(Json.obj("ok", false, "error", rn != null ? rn.path("error").asText("写入剪贴板失败") : "写入剪贴板失败"));
        } catch (Throwable e) {
            Log.error("复制到公众号失败", e);
            return Json.write(Json.obj("ok", false, "error", e.getMessage()));
        }
    }

    public String copyHtmlToClipboard(String html, String plain) {
        return GenesisApp.clipboard.copyRich(html == null ? "" : html, plain == null ? "" : plain);
    }

    // ============================================================
    // 长图 / PDF（异步，完成后回调 onExportDone）
    // ============================================================
    public static final class DocPull {
        public String doc; public String css; public String title; public String docId;
        String docId() { return docId; }
    }

    private DocPull pullDoc(String docId) {
        String script = "(function(){var d=null;(G.App.docs||[]).forEach(function(x){if(x.id===" + GenesisApp.jsStr(docId) + ")d=x;});if(!d)return null;" +
                "return JSON.stringify({doc:G.Model.serialize(d),css:d.exportCss||'',title:d.title||''});})()";
        String s = app.js(script);
        if (s == null || s.isBlank() || "null".equals(s)) return null;
        DocPull p = Json.read(s, DocPull.class);
        p.docId = docId;
        return p;
    }

    public void exportLongImage(String docId, String optsJson) {
        DocPull pull = pullDoc(docId);
        if (pull == null) { GenesisApp.callApi("onExportDone", Json.write(Json.obj("ok", false, "error", "文档未找到"))); return; }
        JsonNode o = Json.treeOrNull(optsJson == null ? "{}" : optsJson);
        String format = "jpg".equalsIgnoreCase(optStr(o, "format", "png")) ? "jpg" : "png";
        String name = IoUtil.sanitizeFileName(optStr(o, "fileName", (pull.title == null ? "文章" : pull.title) + "_长图"));
        File f = showSave("导出高清长图", name + "." + format, "." + format, format.equals("png") ? "PNG 图片" : "JPG 图片");
        if (f == null) return; // 用户取消
        Path target = f.toPath();
        if (!target.getFileName().toString().toLowerCase().endsWith("." + format)) target = target.resolveSibling(target.getFileName() + "." + format);
        final Path tgt = target;
        runAsync("导出长图", () -> renderLongImageFiles(pull, optsJson, tgt));
    }

    /** 不弹对话框的长图导出（自检 / 自动化使用，阻塞直到完成）。 */
    public String exportLongImageTo(String docId, String optsJson, Path target) throws Exception {
        DocPull pull = pullDoc(docId);
        if (pull == null) return Json.write(Json.obj("ok", false, "error", "文档未找到"));
        java.util.concurrent.Future<String> fut = GenesisApp.exportPool.submit(() -> renderLongImageFiles(pull, optsJson, target));
        return fut.get();
    }

    /**
     * 渲染长图到文件：普通文章生成单张；超长文章自动按卷拆分为多张连续图片（name_1.png、name_2.png…），不截断内容。
     * 任何缺图/加载超时都会抛错，不生成不完整的文件。
     */
    private String renderLongImageFiles(DocPull pull, String optsJson, Path target) {
        try {
            JsonNode o = Json.treeOrNull(optsJson == null ? "{}" : optsJson);
            String format = "jpg".equalsIgnoreCase(optStr(o, "format", "png")) ? "jpg" : "png";
            int width = Math.max(280, Math.min(1400, optInt(o, "imgWidth", 750)));
            double scale = Math.max(1, Math.min(4, optDouble(o, "scale", 2)));
            double quality = optDouble(o, "quality", 0.92);
            List<byte[]> parts = renderer.renderVolumes(pull.doc, pull.css, pull.docId(), width, scale, format, quality);
            String ext = "." + format;
            String base = target.getFileName().toString();
            if (base.toLowerCase().endsWith(ext)) base = base.substring(0, base.length() - ext.length());
            Path dir = target.toAbsolutePath().getParent();
            List<String> files = new ArrayList<>();
            long total = 0;
            if (parts.size() == 1) {
                IoUtil.writeAtomic(target, parts.get(0));
                files.add(target.getFileName().toString());
                total = parts.get(0).length;
            } else {
                for (int i = 0; i < parts.size(); i++) {
                    Path fp = dir.resolve(base + "_" + (i + 1) + ext);
                    IoUtil.writeAtomic(fp, parts.get(i));
                    files.add(fp.getFileName().toString());
                    total += parts.get(i).length;
                }
            }
            rememberDir(target);
            ObjectNode res = Json.obj("ok", true, "path", parts.size() == 1 ? target.toAbsolutePath().toString() : dir.toString());
            if (parts.size() == 1) {
                res.put("message", "已导出高清长图 " + format.toUpperCase() + "（" + IoUtil.formatSize(total) + "）");
            } else {
                res.put("message", "文章较长，已按完整内容拆分为 " + parts.size() + " 张连续长图（" + files.get(0) + " … " + files.get(files.size() - 1) + "，合计 " + IoUtil.formatSize(total) + "）");
                var det = res.putArray("details");
                det.add("为避免单张图片超长被截断，按从上到下的顺序拆分为多张，按文件名序号拼接即为完整文章");
                for (String fn : files) det.add(fn);
            }
            return Json.write(res);
        } catch (Throwable e) {
            Log.error("导出长图失败", e);
            return Json.write(Json.obj("ok", false, "error", e.getMessage() == null ? "导出失败" : e.getMessage()));
        }
    }

    public void exportPdf(String docId, String optsJson) {
        DocPull pull = pullDoc(docId);
        if (pull == null) { GenesisApp.callApi("onExportDone", Json.write(Json.obj("ok", false, "error", "文档未找到"))); return; }
        JsonNode o = Json.treeOrNull(optsJson == null ? "{}" : optsJson);
        String name = IoUtil.sanitizeFileName(optStr(o, "fileName", (pull.title == null ? "文章" : pull.title) + ".pdf"));
        if (!name.toLowerCase().endsWith(".pdf")) name += ".pdf";
        File f = showSave("导出 PDF", name, ".pdf", "PDF 文档");
        if (f == null) return;
        Path target = f.toPath();
        if (!target.getFileName().toString().toLowerCase().endsWith(".pdf")) target = target.resolveSibling(target.getFileName() + ".pdf");
        final Path tgt = target;
        runAsync("导出 PDF", () -> renderPdfFile(pull, optsJson, tgt));
    }

    /** 不弹对话框的 PDF 导出（自检 / 自动化使用，阻塞直到完成）。 */
    public String exportPdfTo(String docId, String optsJson, Path target) throws Exception {
        DocPull pull = pullDoc(docId);
        if (pull == null) return Json.write(Json.obj("ok", false, "error", "文档未找到"));
        java.util.concurrent.Future<String> fut = GenesisApp.exportPool.submit(() -> renderPdfFile(pull, optsJson, target));
        return fut.get();
    }

    /** 渲染 PDF：按卷渲染无损 PNG（覆盖完整正文），逐卷解码并切片追加到同一个 PDF，内存占用与文章长度解耦。 */
    private String renderPdfFile(DocPull pull, String optsJson, Path target) {
        try {
            JsonNode o = Json.treeOrNull(optsJson == null ? "{}" : optsJson);
            int width = Math.max(480, Math.min(1200, optInt(o, "imgWidth", 750)));
            double scale = Math.max(1, Math.min(3, optDouble(o, "pdfScale", 1.5)));
            List<byte[]> parts = renderer.renderVolumes(pull.doc, pull.css, pull.docId(), width, scale, "png", 1.0);
            byte[] pdf;
            int pages;
            try (org.apache.pdfbox.pdmodel.PDDocument pdoc = new org.apache.pdfbox.pdmodel.PDDocument()) {
                for (byte[] png : parts) {
                    BufferedImage img = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(png));
                    if (img == null) throw new IOException("渲染图像解码失败");
                    ExportRenderer.addImagePages(pdoc, img);
                }
                pages = pdoc.getNumberOfPages();
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                pdoc.save(bo);
                pdf = bo.toByteArray();
            }
            IoUtil.writeAtomic(target, pdf);
            rememberDir(target);
            ObjectNode res = Json.obj("ok", true, "path", target.toAbsolutePath().toString());
            res.put("message", "已导出 PDF（" + pages + " 页，" + IoUtil.formatSize(pdf.length) + "）");
            return Json.write(res);
        } catch (Throwable e) {
            Log.error("导出 PDF 失败", e);
            return Json.write(Json.obj("ok", false, "error", e.getMessage() == null ? "导出失败" : e.getMessage()));
        }
    }

    /** 自检 / 自动化：把长图渲染（第一卷）为字节。 */
    public byte[] renderForTest(String docId, int width, double scale, String format, double quality) throws Exception {
        DocPull pull = pullDoc(docId);
        if (pull == null) throw new IOException("文档未找到");
        return renderer.render(pull.doc, pull.css, docId, width, scale, format, quality);
    }

    /** 自检 / 自动化：渲染全部卷，返回各卷字节。 */
    public List<byte[]> renderVolumesForTest(String docId, int width, double scale, String format, double quality) throws Exception {
        DocPull pull = pullDoc(docId);
        if (pull == null) throw new IOException("文档未找到");
        return renderer.renderVolumes(pull.doc, pull.css, docId, width, scale, format, quality);
    }

    // ============================================================
    // 文本文件导入导出
    // ============================================================
    public String exportTextFile(String suggestedName, String content, String filterKind) {
        try {
            String name = IoUtil.sanitizeFileName(suggestedName == null || suggestedName.isBlank() ? "导出.txt" : suggestedName);
            String ext = name.contains(".") ? name.substring(name.lastIndexOf('.')) : ".txt";
            String desc = switch (filterKind == null ? "text" : filterKind) { case "md" -> "Markdown 文本"; case "gtpl" -> "起源图文模板"; default -> "文本文件"; };
            File f = GenesisApp.fx(() -> {
                FileChooser fc = new FileChooser();
                fc.setTitle("导出文本文件");
                File last = lastDirFile();
                if (last != null) fc.setInitialDirectory(last);
                fc.setInitialFileName(name);
                fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(desc + " (*" + ext + ")", "*" + ext));
                fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("所有文件", "*.*"));
                return fc.showSaveDialog(GenesisApp.INSTANCE.stage);
            });
            if (f == null) return Json.write(Json.obj("ok", false, "canceled", true));
            Path p = f.toPath();
            IoUtil.writeAtomic(p, (content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
            rememberDir(p);
            return Json.write(Json.obj("ok", true, "path", p.toAbsolutePath().toString()));
        } catch (Exception e) { return Json.write(Json.obj("ok", false, "error", e.getMessage())); }
    }

    public String readTextFile(String filterKind) {
        try {
            File f = GenesisApp.fx(() -> {
                FileChooser fc = new FileChooser();
                fc.setTitle("读取文本文件");
                File last = lastDirFile();
                if (last != null) fc.setInitialDirectory(last);
                fc.getExtensionFilters().addAll(
                        new FileChooser.ExtensionFilter("文本文件 (*.txt;*.md;*.text;*.markdown)", "*.txt", "*.md", "*.text", "*.markdown", "*.TXT", "*.MD"),
                        new FileChooser.ExtensionFilter("所有文件", "*.*"));
                return fc.showOpenDialog(GenesisApp.INSTANCE.stage);
            });
            if (f == null) return Json.write(Json.obj("ok", false, "canceled", true));
            if (f.length() > 8L * 1024 * 1024) return Json.write(Json.obj("ok", false, "error", "文件过大（超过 8MB）"));
            String content = TableFileService.decodeText(Files.readAllBytes(f.toPath()));
            rememberDir(f.toPath());
            return Json.write(Json.obj("ok", true, "name", f.getName(), "content", content));
        } catch (Exception e) { return Json.write(Json.obj("ok", false, "error", e.getMessage())); }
    }
}
