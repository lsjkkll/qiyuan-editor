package cn.genesis.editor.importer;

import cn.genesis.editor.model.ArticleDocument;
import cn.genesis.editor.model.Asset;
import cn.genesis.editor.model.AssetMeta;
import cn.genesis.editor.model.AssetStore;
import cn.genesis.editor.model.DocNode;
import cn.genesis.editor.model.ImportReport;
import cn.genesis.editor.util.Ids;
import cn.genesis.editor.util.ImageUtil;
import cn.genesis.editor.util.Json;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 旧版原型（单文件 HTML 编辑器）导入：安全解析 <script id="seed" type="application/json">，
 * 只读取文章数据与内嵌图片，不把旧编辑器的界面元素当作正文，也不执行其中脚本。
 */
public class LegacySeedImporter {

    private static final Pattern SEED = Pattern.compile("<script[^>]*\\bid\\s*=\\s*[\"']?seed[\"']?[^>]*>([\\s\\S]*?)</script>", Pattern.CASE_INSENSITIVE);

    /** 是否包含可识别的旧版 seed 数据。 */
    public static boolean hasSeed(String html) {
        if (html == null) return false;
        Matcher m = SEED.matcher(html);
        if (!m.find()) return false;
        String body = m.group(1).trim();
        return body.startsWith("{") && body.contains("\"chapters\"") && body.contains("\"doc\"");
    }

    public ImportResult importHtml(String html, String sourceName) {
        ImportResult result = new ImportResult();
        ImportReport report = new ImportReport();
        report.mode = "legacy";
        report.sourceFile = sourceName;
        result.report = report;
        result.sourcePath = sourceName;

        Matcher m = SEED.matcher(html);
        if (!m.find()) throw new IllegalArgumentException("未找到 seed 数据");
        JsonNode root = Json.tree(m.group(1));
        JsonNode docNode = root.path("doc");
        AssetStore store = new AssetStore();
        Map<String, String> picToAsset = new LinkedHashMap<>();

        // 内嵌图片：pics = { p1: "data:image/jpeg;base64,..." }
        JsonNode pics = root.path("pics");
        if (pics.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> it = pics.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                String key = e.getKey();
                String uri = e.getValue().asText("");
                Asset a = decodeDataUri(key, uri, report);
                if (a != null) {
                    store.put(a);
                    picToAsset.put(key, a.meta.id);
                } else {
                    report.warnings.add("旧版数据中的图片 " + key + " 无法解码，已标记为缺失。");
                }
            }
        }

        ArticleDocument doc = new ArticleDocument();
        doc.docId = Ids.docId();
        doc.title = docNode.path("title").asText("");
        doc.bodyStyle = textOrNull(root.get("bodyStyle"));
        String paperCss = textOrNull(root.get("paperCss"));
        if (paperCss == null) paperCss = "body{margin:0;background:#edf0f4}\nmain{max-width:680px;margin:auto;background:#fff;box-shadow:0 0 34px #21354a12}";
        doc.exportCss = paperCss.trim() + (paperCss.contains("overflow-wrap") ? "" : "\nmain{overflow-wrap:anywhere}");

        JsonNode chapters = docNode.path("chapters");
        if (chapters.isArray()) {
            for (JsonNode ch : chapters) {
                try {
                    DocNode node = Json.MAPPER.treeToValue(ch, DocNode.class);
                    if (node.tag == null) continue;
                    normalize(node, store, report);
                    doc.chapters.add(node);
                } catch (Exception e) {
                    report.warnings.add("旧版数据中的章节解析失败，已跳过：" + e.getMessage());
                }
            }
        }
        result.doc = doc;
        result.assets = store;
        report.title = doc.title;
        report.chapters = doc.chapters.size();
        report.textCount = doc.textCount();
        report.imageCount = doc.imageCount();
        report.assetCount = store.size();
        if (doc.chapters.isEmpty()) throw new IllegalArgumentException("seed 数据中没有可用的章节内容");
        return result;
    }

    private static void normalize(DocNode n, AssetStore store, ImportReport report) {
        if (n.isTextLeaf() && n.orig == null) n.orig = n.style == null ? "" : n.style;
        if (n.pic != null && !store.contains(n.pic)) {
            report.warnings.add("图片资源 " + n.pic + " 缺失，已用占位框代替。");
            n.missing = true;
            n.missingName = n.pic;
            n.pic = null;
            Map<String, String> mm = new LinkedHashMap<>();
            mm.put("nodeId", n.id); mm.put("name", n.missingName); mm.put("src", n.missingName); mm.put("reason", "missing-local");
            report.missingImages.add(mm);
        }
        if (n.kids != null) for (DocNode k : n.kids) normalize(k, store, report);
    }

    private static String textOrNull(JsonNode n) {
        return n == null || n.isNull() ? null : n.asText();
    }

    private static Asset decodeDataUri(String key, String uri, ImportReport report) {
        if (uri == null) return null;
        int comma = uri.indexOf(',');
        if (!uri.startsWith("data:") || comma < 0) return null;
        String head = uri.substring(5, comma);
        if (!head.contains(";base64")) {
            // 非 base64 的 data URI：尝试 URL 解码
            try {
                byte[] bytes = java.net.URLDecoder.decode(uri.substring(comma + 1), java.nio.charset.StandardCharsets.UTF_8).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
                return makeAsset(key, bytes);
            } catch (Exception e) { return null; }
        }
        try {
            byte[] bytes = Base64.getMimeDecoder().decode(uri.substring(comma + 1));
            return makeAsset(key, bytes);
        } catch (Exception e) {
            return null;
        }
    }

    private static Asset makeAsset(String key, byte[] bytes) {
        String mime = ImageUtil.sniffMime(bytes);
        if (mime == null) return null;
        AssetMeta meta = new AssetMeta();
        meta.id = key;
        meta.mime = mime;
        meta.size = bytes.length;
        int[] wh = ImageUtil.probe(bytes);
        meta.width = wh[0];
        meta.height = wh[1];
        meta.name = key;
        meta.origName = key;
        meta.origin = "embedded";
        meta.hash = ImageUtil.sha256Hex(bytes);
        meta.file = "assets/" + key + "." + ImageUtil.extForMime(mime);
        return new Asset(meta, bytes);
    }
}
