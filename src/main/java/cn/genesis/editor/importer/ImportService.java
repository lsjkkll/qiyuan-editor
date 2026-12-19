package cn.genesis.editor.importer;

import cn.genesis.editor.model.ImportReport;
import cn.genesis.editor.util.Log;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 导入服务统一入口：按文件类型分发到 旧版 seed / 通用 HTML / ZIP 压缩包。
 * 原始文件只读，绝不修改。
 */
public class ImportService {

    private final HtmlArticleImporter htmlImporter = new HtmlArticleImporter();

    /** 从磁盘导入 html / htm / zip（.geditor 由 ProjectIO 处理）。 */
    public ImportResult importFile(Path file) throws IOException {
        String name = file.getFileName().toString();
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".zip")) return importZip(file);
        byte[] bytes = Files.readAllBytes(file);
        String html = decodeHtml(bytes);
        String sourceName = file.toString();
        Path baseDir = file.toAbsolutePath().getParent();
        return importDecoded(html, baseDir, null, sourceName, lower.endsWith(".gz") ? "html" : "html");
    }

    /** 从粘贴的 HTML 源代码导入。 */
    public ImportResult importHtmlText(String html, String sourceName) {
        return importDecoded(html, null, null, sourceName == null ? "粘贴的 HTML" : sourceName, "html");
    }

    /** ZIP：内含 HTML + 图片素材（相对路径）。安全读取，不落盘解压。 */
    public ImportResult importZip(Path file) throws IOException {
        try (ZipBundle zip = new ZipBundle(file)) {
            String htmlEntry = pickHtmlEntry(zip);
            if (htmlEntry == null) {
                ImportResult r = new ImportResult();
                r.report = new ImportReport();
                r.report.ok = false;
                r.report.error = "压缩包内没有找到 HTML 文件。";
                return r;
            }
            byte[] bytes = zip.read(htmlEntry);
            if (bytes == null) throw new IOException("无法读取压缩包内的 HTML 文件");
            String html = decodeHtml(bytes);
            ImportResult res = importDecoded(html, null, zip, file.toString(), "zip");
            res.report.mode = "zip";
            res.report.warnings.add("已从压缩包内读取文章：" + htmlEntry);
            return res;
        }
    }

    private String pickHtmlEntry(ZipBundle zip) {
        String best = null;
        int bestDepth = Integer.MAX_VALUE;
        for (String n : zip.names()) {
            String low = n.toLowerCase(Locale.ROOT);
            if (n.startsWith("__MACOSX/") || n.contains("/__MACOSX/")) continue;
            if (n.startsWith("._")) continue;
            if (!(low.endsWith(".html") || low.endsWith(".htm"))) continue;
            int depth = (int) n.chars().filter(c -> c == '/').count();
            boolean isIndex = low.endsWith("index.html") || low.endsWith("index.htm");
            if (best == null || depth < bestDepth || (depth == bestDepth && isIndex && !best.toLowerCase(Locale.ROOT).contains("index"))) {
                best = n;
                bestDepth = depth;
            }
        }
        return best;
    }

    private ImportResult importDecoded(String html, Path baseDir, ZipBundle zip, String sourceName, String mode) {
        if (html == null || html.isBlank()) {
            ImportResult r = new ImportResult();
            r.report = new ImportReport();
            r.report.ok = false;
            r.report.error = "文件内容为空。";
            return r;
        }
        if (LegacySeedImporter.hasSeed(html)) {
            try {
                ImportResult r = new LegacySeedImporter().importHtml(html, sourceName);
                r.report.mode = "legacy";
                return r;
            } catch (Exception e) {
                Log.warn("旧版 seed 解析失败，回退到通用 HTML 导入: " + e.getMessage());
                ImportReport note = new ImportReport();
                note.warnings.add("旧版编辑器数据解析不完整，已按普通 HTML 导入。");
                ImportResult r = htmlImporter.importHtml(html, baseDir, zip, sourceName);
                r.report.warnings.addAll(note.warnings);
                return r;
            }
        }
        return htmlImporter.importHtml(html, baseDir, zip, sourceName);
    }

    /** 把 HTML 片段（剪贴板 / 源代码模式 / 素材库）转换为节点列表 JSON。 */
    public String convertFragmentToJson(String html) {
        ImportReport report = new ImportReport();
        var nodes = htmlImporter.convertFragment(html == null ? "" : html, "fragment", new cn.genesis.editor.model.AssetStore(), report);
        var obj = cn.genesis.editor.util.Json.obj();
        obj.set("nodes", cn.genesis.editor.util.Json.MAPPER.valueToTree(nodes));
        obj.set("report", cn.genesis.editor.util.Json.MAPPER.valueToTree(report));
        return cn.genesis.editor.util.Json.write(obj);
    }

    // ------------------------------------------------------------------
    // 字符集检测：BOM / <meta charset> / 回退 UTF-8 与 GBK
    // ------------------------------------------------------------------

    public static String decodeHtml(byte[] bytes) {
        if (bytes == null) return "";
        // BOM
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
        }
        // 查看头部是否有 meta charset
        int headLen = Math.min(bytes.length, 8192);
        String head = new String(bytes, 0, headLen, StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
        String declared = null;
        Matcher m = Pattern.compile("<meta[^>]+charset\\s*=\\s*[\"']?\\s*([a-z0-9_\\-]+)").matcher(head);
        if (m.find()) declared = m.group(1);
        if (declared != null) {
            try {
                Charset cs = Charset.forName(declared.equals("gb2312") ? "GBK" : declared);
                return strictDecode(bytes, cs);
            } catch (Exception ignored) { }
        }
        // 先尝试严格 UTF-8
        try {
            return strictDecode(bytes, StandardCharsets.UTF_8);
        } catch (CharacterCodingException e) {
            // 再尝试 GBK（中文 Windows 常见）
            try {
                return strictDecode(bytes, Charset.forName("GBK"));
            } catch (Exception e2) {
                return new String(bytes, StandardCharsets.UTF_8);
            }
        }
    }

    private static String strictDecode(byte[] bytes, Charset cs) throws CharacterCodingException {
        return cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString();
    }

    /** 宽松解析（用于探测）：返回 Jsoup 文档（按检测出的字符集）。 */
    public static Document parseLenient(byte[] bytes) {
        try {
            return Jsoup.parse(new ByteArrayInputStream(bytes), null, "");
        } catch (IOException e) {
            return Jsoup.parse(decodeHtml(bytes));
        }
    }

    /** 提取 HTML 中所有样式节点（供测试 / 调试）。 */
    public static String collectStyleText(Document doc) {
        StringBuilder sb = new StringBuilder();
        for (Element e : doc.select("style")) sb.append(e.data()).append('\n');
        return sb.toString();
    }
}
