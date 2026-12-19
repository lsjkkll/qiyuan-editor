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
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
        final String[] holder = {ext};
        return GenesisApp.fx(() -> {
            FileChooser fc = new FileChooser();
            fc.setTitle(title);
            File last = lastDirFile();
            if (last != null) fc.setInitialDirectory(last);
            fc.setInitialFileName(suggestedName);
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(filterDesc + " (*" + holder[0] + ")", "*" + holder[0]));
            return fc.showSaveDialog(GenesisApp.INSTANCE.stage);
        });
    }

    // ============================================================
    // 单文件 HTML
    // ============================================================
    public String exportSingleHtml(String docId, String articleHtml, String title, String optsJson) {
        try {
            DocSession s = registry.get(docId);
            if (s == null) return Json.write(Json.obj("ok", false, "error", "文档未打开"));
            JsonNode o = Json.treeOrNull(optsJson == null ? "{}" : optsJson);
            String name = IoUtil.sanitizeFileName(optStr(o, "fileName", title == null ? "文章" : title));
            File f = showSave("导出单文件 HTML", name + ".html", ".html", "网页文件");
            if (f == null) return Json.write(Json.obj("ok", false, "canceled", true));
            Path p = f.toPath();
            if (!p.getFileName().toString().toLowerCase().endsWith(".html")) p = p.resolveSibling(p.getFileName() + ".html");
            return coreSingleHtml(docId, articleHtml, title, optsJson, p);
        } catch (Throwable e) {
            Log.error("导出单文件 HTML 失败", e);
            return Json.write(Json.obj("ok", false, "error", e.getMessage()));
        }
    }

    /** 单文件 HTML 导出核心（不弹对话框）。 */
    public String coreSingleHtml(String docId, String articleHtml, String title, String optsJson, Path target) {
        try {
            DocSession s = registry.get(docId);
            if (s == null) return Json.write(Json.obj("ok", false, "error", "文档未打开"));
            JsonNode o = Json.treeOrNull(optsJson == null ? "{}" : optsJson);
            double quality = optDouble(o, "quality", GenesisApp.settings.getInt("exportQuality", 92) / 100.0);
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
    public String exportHtmlFolder(String docId, String articleHtml, String title, String css, String optsJson) {
        docCheck:
        {
            if (registry.get(docId) == null) return Json.write(Json.obj("ok", false, "error", "文档未打开"));
        }
        File dir = GenesisApp.fx(() -> {
            DirectoryChooser dc = new DirectoryChooser();
            dc.setTitle("选择导出位置（将在其中创建 HTML 文件夹）");
            File last = lastDirFile();
            if (last != null) dc.setInitialDirectory(last);
            return dc.showDialog(GenesisApp.INSTANCE.stage);
        });
        if (dir == null) return Json.write(Json.obj("ok", false, "canceled", true));
        return coreHtmlFolder(docId, articleHtml, title, css, optsJson, dir.toPath());
    }

    /** HTML + 素材文件夹导出核心：在 parentDir 下创建唯一子文件夹。 */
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
            List<String> done = new ArrayList<>();
            int written = 0;
            while (m.find()) {
                String pic = java.net.URLDecoder.decode(m.group(2), StandardCharsets.UTF_8);
                if (done.contains(pic)) continue;
                done.add(pic);
                Asset a = s.store.get(pic);
                if (a == null) continue;
                byte[] data = ImageUtil.recompress(a.data, a.meta.mime, quality, maxSide);
                String outMime = ImageUtil.sniffMime(data);
                String ext = outMime != null ? ImageUtil.extForMime(outMime) : ImageUtil.extForMime(a.meta.mime);
                String fname = pic + "." + ext;
                IoUtil.writeAtomic(images.resolve(fname), data);
                written++;
            }
            String relHtml = HtmlAssembler.relativize(articleHtml, s.store, "images/");
            IoUtil.writeAtomic(styles.resolve("article.css"), finalCss(css).getBytes(StandardCharsets.UTF_8));
            String index = "<!DOCTYPE html>\n<html lang=\"zh-CN\">\n<head>\n<meta charset=\"UTF-8\">\n<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n<title>"
                    + HtmlAssembler.esc(title == null ? "" : title) + "</title>\n<link rel=\"stylesheet\" href=\"styles/article.css\">\n</head>\n<body>\n<main class=\"gen-article\">\n"
                    + relHtml + "\n</main>\n</body>\n</html>\n";
            Path indexFile = out.resolve("index.html");
            IoUtil.writeAtomic(indexFile, index.getBytes(StandardCharsets.UTF_8));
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
    public String exportPasteKit(String docId, String articleHtml, String title, String plainText) {
        if (registry.get(docId) == null) return Json.write(Json.obj("ok", false, "error", "文档未打开"));
        File dir = GenesisApp.fx(() -> {
            DirectoryChooser dc = new DirectoryChooser();
            dc.setTitle("选择导出位置（将在其中创建公众号粘贴版文件夹与压缩包）");
            File last = lastDirFile();
            if (last != null) dc.setInitialDirectory(last);
            return dc.showDialog(GenesisApp.INSTANCE.stage);
        });
        if (dir == null) return Json.write(Json.obj("ok", false, "canceled", true));
        return corePasteKit(docId, articleHtml, title, plainText, dir.toPath());
    }

    /** 公众号粘贴版导出核心：在 parentDir 下创建“<标题>_公众号粘贴版”文件夹及同名 zip。 */
    public String corePasteKit(String docId, String articleHtml, String title, String plainText, Path parentDir) {
        try {
            DocSession s = registry.get(docId);
            if (s == null) return Json.write(Json.obj("ok", false, "error", "文档未打开"));
            String name = IoUtil.sanitizeFileName(title == null || title.isBlank() ? "文章" : title);
            if (name.length() > 30) name = name.substring(0, 30);
            Path out = ProjectService.uniqueDir(parentDir, name + "_公众号粘贴版");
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
            Path zip = out.getParent().resolve(out.getFileName().toString() + ".zip");
            zipDir(out, zip);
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

    private static void zipDir(Path dir, Path zipFile) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipFile), StandardCharsets.UTF_8)) {
            try (var stream = Files.walk(dir)) {
                List<Path> files = new ArrayList<>();
                stream.filter(Files::isRegularFile).sorted().forEach(files::add);
                String base = dir.getFileName().toString();
                for (Path f : files) {
                    String rel = dir.relativize(f).toString().replace('\\', '/');
                    zos.putNextEntry(new ZipEntry(base + "/" + rel));
                    zos.write(Files.readAllBytes(f));
                    zos.closeEntry();
                }
            }
        }
        IoUtil.writeAtomic(zipFile, Files.readAllBytes(zipFile));
    }

    // ============================================================
    // 复制到公众号 / 剪贴板
    // ============================================================
    public String copyWechat(String docId, String html, String plain) {
        try {
            DocSession s = registry.get(docId);
            if (s == null) return Json.write(Json.obj("ok", false, "error", "文档未打开"));
            int qualityPct = GenesisApp.settings.getInt("exportQuality", 92);
            double quality = qualityPct <= 0 ? 1.0 : qualityPct / 100.0;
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
        if (f == null) { GenesisApp.callApi("onExportDone", Json.write(Json.obj("ok", false, "canceled", true))); return; }
        Path target = f.toPath();
        if (!target.getFileName().toString().toLowerCase().endsWith("." + format)) target = target.resolveSibling(target.getFileName() + "." + format);
        launchLongImage(pull, optsJson, target, null);
    }

    /** 不弹对话框的长图导出（自检 / 自动化使用，阻塞直到完成）。 */
    public String exportLongImageTo(String docId, String optsJson, Path target) throws Exception {
        DocPull pull = pullDoc(docId);
        if (pull == null) return Json.write(Json.obj("ok", false, "error", "文档未找到"));
        java.util.concurrent.Future<String> fut = GenesisApp.exportPool.submit(() -> (renderLongImage(pull, optsJson, target) ? Json.write(Json.obj("ok", true, "path", target.toAbsolutePath().toString())) : Json.write(Json.obj("ok", false, "error", "渲染失败"))));
        return fut.get();
    }

    private void launchLongImage(DocPull pull, String optsJson, Path target, Object unused) {
        GenesisApp.exportPool.submit(() -> {
            try {
                JsonNode o = Json.treeOrNull(optsJson == null ? "{}" : optsJson);
                String format = "jpg".equalsIgnoreCase(optStr(o, "format", "png")) ? "jpg" : "png";
                if (!renderLongImage(pull, optsJson, target)) throw new IOException("渲染失败");
                long size = Files.size(target);
                rememberDir(target);
                ObjectNode res = Json.obj("ok", true, "path", target.toAbsolutePath().toString());
                res.put("message", "已导出高清长图 " + format.toUpperCase() + "（" + IoUtil.formatSize(size) + "）");
                GenesisApp.callApi("onExportDone", Json.write(res));
            } catch (Throwable e) {
                Log.error("导出长图失败", e);
                GenesisApp.callApi("onExportDone", Json.write(Json.obj("ok", false, "error", e.getMessage() == null ? "导出失败" : e.getMessage())));
            }
        });
    }

    private boolean renderLongImage(DocPull pull, String optsJson, Path target) throws Exception {
        JsonNode o = Json.treeOrNull(optsJson == null ? "{}" : optsJson);
        String format = "jpg".equalsIgnoreCase(optStr(o, "format", "png")) ? "jpg" : "png";
        int width = Math.max(280, Math.min(1400, optInt(o, "imgWidth", 750)));
        double scale = Math.max(1, Math.min(4, optDouble(o, "scale", 2)));
        double quality = optDouble(o, "quality", 0.92);
        byte[] bytes = renderer.render(pull.doc, pull.css, pull.docId(), width, scale, format, quality);
        IoUtil.writeAtomic(target, bytes);
        return true;
    }

    public void exportPdf(String docId, String optsJson) {
        DocPull pull = pullDoc(docId);
        if (pull == null) { GenesisApp.callApi("onExportDone", Json.write(Json.obj("ok", false, "error", "文档未找到"))); return; }
        JsonNode o = Json.treeOrNull(optsJson == null ? "{}" : optsJson);
        String name = IoUtil.sanitizeFileName(optStr(o, "fileName", (pull.title == null ? "文章" : pull.title) + ".pdf"));
        if (!name.toLowerCase().endsWith(".pdf")) name += ".pdf";
        File f = showSave("导出 PDF", name, ".pdf", "PDF 文档");
        if (f == null) { GenesisApp.callApi("onExportDone", Json.write(Json.obj("ok", false, "canceled", true))); return; }
        Path target = f.toPath();
        if (!target.getFileName().toString().toLowerCase().endsWith(".pdf")) target = target.resolveSibling(target.getFileName() + ".pdf");
        final Path tgt = target;
        GenesisApp.exportPool.submit(() -> {
            try {
                if (!renderPdf(pull, optsJson, tgt)) throw new IOException("渲染失败");
                long size = Files.size(tgt);
                rememberDir(tgt);
                ObjectNode res = Json.obj("ok", true, "path", tgt.toAbsolutePath().toString());
                res.put("message", "已导出 PDF（" + IoUtil.formatSize(size) + "）");
                GenesisApp.callApi("onExportDone", Json.write(res));
            } catch (Throwable e) {
                Log.error("导出 PDF 失败", e);
                GenesisApp.callApi("onExportDone", Json.write(Json.obj("ok", false, "error", e.getMessage() == null ? "导出失败" : e.getMessage())));
            }
        });
    }

    /** 不弹对话框的 PDF 导出（自检 / 自动化使用，阻塞直到完成）。 */
    public String exportPdfTo(String docId, String optsJson, Path target) throws Exception {
        DocPull pull = pullDoc(docId);
        if (pull == null) return Json.write(Json.obj("ok", false, "error", "文档未找到"));
        java.util.concurrent.Future<String> fut = GenesisApp.exportPool.submit(() -> (renderPdf(pull, optsJson, target) ? Json.write(Json.obj("ok", true, "path", target.toAbsolutePath().toString())) : Json.write(Json.obj("ok", false, "error", "渲染失败"))));
        return fut.get();
    }

    private boolean renderPdf(DocPull pull, String optsJson, Path target) throws Exception {
        JsonNode o = Json.treeOrNull(optsJson == null ? "{}" : optsJson);
        int width = Math.max(480, Math.min(1200, optInt(o, "imgWidth", 750)));
        double scale = Math.max(1, Math.min(3, optDouble(o, "pdfScale", 1.5)));
        byte[] png = renderer.render(pull.doc, pull.css, pull.docId(), width, scale, "png", 1.0);
        BufferedImage img = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(png));
        if (img == null) throw new IOException("渲染图像解码失败");
        byte[] pdf = ExportRenderer.toPdf(img);
        IoUtil.writeAtomic(target, pdf);
        return true;
    }

    /** 自检 / 自动化：把长图或 PDF 渲染到指定路径（不弹对话框）。 */
    public byte[] renderForTest(String docId, int width, double scale, String format, double quality) throws Exception {
        DocPull pull = pullDoc(docId);
        if (pull == null) throw new IOException("文档未找到");
        return renderer.render(pull.doc, pull.css, docId, width, scale, format, quality);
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
