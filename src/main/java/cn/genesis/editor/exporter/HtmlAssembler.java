package cn.genesis.editor.exporter;

import cn.genesis.editor.model.ArticleDocument;
import cn.genesis.editor.model.AssetMeta;
import cn.genesis.editor.model.AssetStore;
import cn.genesis.editor.util.CssSanitizer;
import cn.genesis.editor.util.ImageUtil;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 静态 HTML 拼装：把模型中 genesis://asset/… 图片占位地址内联为 Base64 或改写为相对路径，生成可直接打开的 HTML。 */
public final class HtmlAssembler {
    private HtmlAssembler() { }

    private static final Pattern ASSET_SRC = Pattern.compile("src=\"genesis://asset/([^/\"]+)/([^\"]+)\"");
    private static final Pattern IMG_TAG = Pattern.compile("<img\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern SRC_ATTR = Pattern.compile("src=\"genesis://asset/([^/\"]+)/([^\"]+)\"");

    public static final String PLACEHOLDER_CSS =
            ".imgMissing{display:flex;flex-direction:column;align-items:center;justify-content:center;gap:3px;box-sizing:border-box;" +
            "min-height:110px;border:1.5px dashed #b9c4d4;border-radius:6px;color:#7c8ca4;text-align:center;background:#f4f7fb;padding:10px 12px;font-size:13px;line-height:1.6}" +
            ".imgMissing b{font-weight:600;color:#5a6a83}.imgMissing small{font-size:12px;color:#93a0b5}" +
            ".gen-article{box-sizing:border-box;overflow-wrap:anywhere;word-break:break-word}" +
            ".gen-article img{max-width:100%;height:auto}";

    public static class InlineResult {
        public String html;
        public int images;
        public int inlined;
        public int missing;
    }

    private static String decode(String s) {
        try { return URLDecoder.decode(s, StandardCharsets.UTF_8); } catch (Exception e) { return s; }
    }

    /** 把 genesis://asset 图片内联为 data URI（按质量/最长边重编码）。缺失的图片不计数。 */
    public static InlineResult inlineAssets(String html, AssetStore store, double quality, int maxSide) {
        InlineResult r = new InlineResult();
        Matcher m = ASSET_SRC.matcher(html == null ? "" : html);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            r.images++;
            String pic = decode(m.group(2));
            AssetMeta meta = store == null ? null : store.meta(pic);
            byte[] data = store == null ? null : store.bytes(pic);
            if (meta == null || data == null) {
                r.missing++;
                m.appendReplacement(sb, Matcher.quoteReplacement("src=\"\" data-missing=\"1\""));
                continue;
            }
            byte[] out = data;
            String mime = meta.mime != null ? meta.mime : ImageUtil.sniffMime(data);
            try { out = ImageUtil.recompress(data, mime, quality, maxSide); } catch (Exception ignored) { }
            String outMime = ImageUtil.sniffMime(out);
            if (outMime == null) outMime = mime != null ? mime : "image/png";
            String uri = "data:" + outMime + ";base64," + Base64.getEncoder().encodeToString(out);
            m.appendReplacement(sb, Matcher.quoteReplacement("src=\"" + uri + "\""));
            r.inlined++;
        }
        m.appendTail(sb);
        r.html = sb.toString();
        return r;
    }

    /** 把 genesis://asset 图片改写为相对路径（prefix 例如 "assets/" 或 "images/"）。 */
    public static String relativize(String html, AssetStore store, String prefix) {
        return relativize(html, store, prefix, null);
    }

    /**
     * 把 genesis://asset 图片改写为相对路径；nameMap（picId → 实际写出的文件名）优先于按原始 mime 推断的默认文件名，
     * 用于重编码后输出格式/扩展名与原始素材不同的情况（如 WebP 重编码为 JPEG）。
     */
    public static String relativize(String html, AssetStore store, String prefix, java.util.Map<String, String> nameMap) {
        Matcher m = ASSET_SRC.matcher(html == null ? "" : html);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String pic = decode(m.group(2));
            AssetMeta meta = store == null ? null : store.meta(pic);
            String file = null;
            if (nameMap != null) file = nameMap.get(pic);
            if (file == null) {
                if (meta == null) { m.appendReplacement(sb, Matcher.quoteReplacement("src=\"\"")); continue; }
                file = pic + "." + ImageUtil.extForMime(meta.mime);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement("src=\"" + prefix + file + "\""));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** 转义 HTML 文本。 */
    public static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** 生成独立 HTML 文档（无任何脚本）。css 会先经过清洗。 */
    public static String standalone(String bodyHtml, String title, String css) {
        String safeCss = CssSanitizer.sanitize(css == null ? "" : css);
        return "<!DOCTYPE html>\n<html lang=\"zh-CN\">\n<head>\n<meta charset=\"UTF-8\">\n" +
                "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n" +
                "<title>" + esc(title == null ? "" : title) + "</title>\n" +
                "<style>\n" + safeCss + "\n" + PLACEHOLDER_CSS + "\n</style>\n</head>\n<body>\n" +
                "<main class=\"gen-article\">\n" + bodyHtml + "\n</main>\n</body>\n</html>\n";
    }

    public static class KitResult {
        public String html;
        public int images;
    }

    /**
     * 公众号粘贴版：把每个 img 标签按出现顺序替换为可读的占位标记“【图片01】”，并返回按顺序排列的图片 pic id 列表（由调用方写文件）。
     */
    public static KitResult placeholderize(String html, AssetStore store) {
        KitResult kr = new KitResult();
        Matcher m = IMG_TAG.matcher(html == null ? "" : html);
        StringBuffer sb = new StringBuffer();
        int idx = 0;
        while (m.find()) {
            String tag = m.group();
            Matcher sm = SRC_ATTR.matcher(tag);
            if (!sm.find()) { m.appendReplacement(sb, Matcher.quoteReplacement("")); continue; }
            idx++;
            String pic = decode(sm.group(2));
            String altM = "";
            Matcher am = Pattern.compile("alt=\"([^\"]*)\"").matcher(tag);
            if (am.find()) altM = am.group(1);
            String label = String.format("%02d", idx) + (altM.isBlank() ? "" : "：" + altM);
            String ph = "<span style=\"display:inline-block;padding:2px 8px;border:1px dashed #185bd4;border-radius:4px;color:#185bd4;font-weight:700;font-size:14px;\">【图片" + esc(label) + "】</span>";
            m.appendReplacement(sb, Matcher.quoteReplacement(ph));
        }
        m.appendTail(sb);
        kr.html = sb.toString();
        kr.images = idx;
        return kr;
    }

    /** 统计 HTML 中缺失图片占位数量。 */
    public static int countMissing(String html) {
        int c = 0, i = 0;
        String s = html == null ? "" : html;
        while ((i = s.indexOf("class=\"imgMissing\"", i)) >= 0) { c++; i += 10; }
        return c;
    }

    /** 文章纯文本（用于粘贴回退）：按模型提取，与 JS 侧一致。 */
    public static String plainText(ArticleDocument doc) {
        StringBuilder sb = new StringBuilder();
        for (var ch : doc.chapters) {
            String t = plainOf(ch).trim();
            if (!t.isEmpty()) { if (sb.length() > 0) sb.append("\n\n"); sb.append(t); }
        }
        return sb.toString();
    }

    private static String plainOf(cn.genesis.editor.model.DocNode n) {
        if (n == null) return "";
        if (n.isImage()) return "";
        StringBuilder sb = new StringBuilder();
        if (n.runs != null) { for (var r : n.runs) if (r.text != null) sb.append(r.text); return sb.toString(); }
        if (n.text != null) return n.text;
        if (n.kids != null) {
            String sep = "tr".equals(n.tag) ? "\t" : "\n";
            boolean first = true;
            for (var k : n.kids) {
                String t = plainOf(k);
                if (t.isEmpty()) continue;
                if (!first) sb.append(sep);
                sb.append(t);
                first = false;
            }
        }
        return sb.toString();
    }
}
