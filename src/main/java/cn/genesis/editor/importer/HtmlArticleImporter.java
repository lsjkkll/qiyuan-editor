package cn.genesis.editor.importer;

import cn.genesis.editor.model.ArticleDocument;
import cn.genesis.editor.model.Asset;
import cn.genesis.editor.model.AssetMeta;
import cn.genesis.editor.model.AssetStore;
import cn.genesis.editor.model.DocNode;
import cn.genesis.editor.model.ImportReport;
import cn.genesis.editor.model.TextRun;
import cn.genesis.editor.util.CssSanitizer;
import cn.genesis.editor.util.Ids;
import cn.genesis.editor.util.ImageUtil;
import cn.genesis.editor.util.StyleSanitizer;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Comment;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 通用 HTML → 文章模型 导入器。
 * 支持：Base64 内嵌、相对路径 / file:// 本地图片、网络图片（标记待下载）、
 * 微信公众号排版（含 data-src 懒加载）、AI 生成 HTML、旧编辑器静态导出等。
 * 导入过程不做"纯文本重排"，而是保留 DOM 结构、内联样式、class 与 <style> 规则。
 */
public class HtmlArticleImporter {

    public static final String BASE_CSS =
            "body{margin:0;background:#edf0f4}" +
            "main{max-width:680px;margin:auto;background:#fff;box-shadow:0 0 34px #21354a12}";

    static final Set<String> DROPPED_TAGS = Set.of(
            "script", "style", "noscript", "iframe", "object", "embed", "applet", "canvas", "svg", "math",
            "video", "audio", "source", "track", "form", "input", "button", "select", "textarea", "option",
            "optgroup", "datalist", "output", "progress", "meter", "link", "meta", "title", "base", "dialog",
            "template", "map", "area", "param", "menuitem", "slot", "portal", "frame", "frameset"
    );

    static final Set<String> INLINE_TAGS = Set.of(
            "span", "strong", "b", "em", "i", "u", "s", "del", "strike", "ins", "sub", "sup", "mark",
            "small", "big", "code", "tt", "kbd", "samp", "var", "font", "a", "abbr", "cite", "q", "time",
            "label", "bdi", "bdo", "dfn", "data", "ruby", "rt", "rp", "wbr"
    );

    static final Set<String> TEXT_BLOCK_TAGS = Set.of(
            "p", "h1", "h2", "h3", "h4", "h5", "h6", "figcaption", "dt", "dd", "summary", "pre"
    );

    static final Set<String> CONTAINER_TAGS = Set.of(
            "section", "div", "article", "main", "header", "footer", "aside", "nav", "ul", "ol", "li",
            "blockquote", "figure", "center", "dl", "details", "address", "fieldset"
    );

    private static final Pattern DATA_URI = Pattern.compile("^data:image/(png|jpe?g|gif|webp|bmp);base64,(.*)$", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    // ------------------------------------------------------------------
    // 公开入口
    // ------------------------------------------------------------------

    /** 导入整篇 HTML。baseDir 可为 null；zip 可为 null。 */
    public ImportResult importHtml(String html, Path baseDir, ZipBundle zip, String sourceName) {
        ImportResult result = new ImportResult();
        ImportReport report = new ImportReport();
        report.mode = zip != null ? "zip" : "html";
        report.sourceFile = sourceName;
        result.report = report;
        result.sourcePath = sourceName;
        if (zip != null) report.warnings.addAll(zip.warnings());

        Document jdoc = Jsoup.parse(html, "");
        String title = jdoc.title().trim();

        // 收集 <style>
        StringBuilder rawCss = new StringBuilder();
        for (Element st : jdoc.select("style")) {
            rawCss.append(st.data()).append('\n');
        }
        String bodyInline = StyleSanitizer.sanitize(jdoc.body().attr("style"));
        Element root = chooseRoot(jdoc);
        String rootInline = StyleSanitizer.sanitize(root.attr("style"));

        Ctx ctx = new Ctx();
        ctx.report = report;
        ctx.baseDir = baseDir;
        ctx.zip = zip;
        ctx.docId = Ids.docId();
        ctx.assets = new AssetStore();

        List<DocNode> top = convertChildren(ctx, root, true);

        // 若根节点是 <main>/<article> 且内容被单一无样式包装 div 包裹，展开包装
        top = unwrapSingleWrapper(top, ctx);

        String sanitizedCss = CssSanitizer.sanitize(rawCss.toString());
        StringBuilder exportCss = new StringBuilder(BASE_CSS);
        if (!bodyInline.isEmpty()) exportCss.append("body{").append(bodyInline).append('}');
        if (!rootInline.isEmpty()) {
            // 根元素自身样式作用到 main 包装（去掉可能与编辑器纸张冲突的属性）
            String rs = StyleSanitizer.stripProps(rootInline, "position", "z-index");
            if (!rs.isEmpty()) exportCss.append("main{").append(rs).append('}');
        }
        if (!sanitizedCss.isEmpty()) exportCss.append('\n').append(sanitizedCss);
        exportCss.append("\nmain{overflow-wrap:anywhere}");

        ChapterBuilder cb = new ChapterBuilder();
        List<DocNode> chapters = cb.build(top, ctx);

        ArticleDocument doc = new ArticleDocument();
        doc.docId = ctx.docId;
        doc.title = title.isEmpty() ? (chapters.isEmpty() ? "未命名文章" : chapters.get(0).name) : title;
        doc.exportCss = exportCss.toString();
        doc.chapters = chapters;

        result.doc = doc;
        result.assets = ctx.assets;
        report.title = doc.title;
        report.chapters = chapters.size();
        report.textCount = doc.textCount();
        report.imageCount = doc.imageCount();
        report.assetCount = ctx.assets.size();
        if (!ctx.unknownTags.isEmpty()) {
            report.warnings.add("以下未知标签已按普通容器处理：" + String.join("、", ctx.unknownTags));
        }
        return result;
    }

    /** 把一段 HTML 片段转换为节点列表（用于剪贴板"保留原格式"粘贴 / 源代码模式 / 素材库 HTML 片段）。 */
    public List<DocNode> convertFragment(String html, String docId, AssetStore store, ImportReport report) {
        Ctx ctx = new Ctx();
        ctx.report = report;
        ctx.docId = docId;
        ctx.assets = store;
        Element body = Jsoup.parseBodyFragment(html, "").body();
        return convertChildren(ctx, body, true);
    }

    private static Element chooseRoot(Document jdoc) {
        Element main = jdoc.selectFirst("main");
        if (main != null && main.childrenSize() > 0) return main;
        Element article = jdoc.selectFirst("article");
        if (article != null && article.childrenSize() > 0) return article;
        return jdoc.body();
    }

    private static List<DocNode> unwrapSingleWrapper(List<DocNode> top, Ctx ctx) {
        int guard = 0;
        while (top.size() == 1 && guard++ < 4) {
            DocNode only = top.get(0);
            if (!isGenericContainer(only) || only.name != null || only.isImage() || only.isTextLeaf()) break;
            List<DocNode> kids = only.kidsOrEmpty();
            if (kids.size() < 2) break;
            // 仅当包装层没有背景/边框等明显的"卡片"外观时才展开，避免破坏视觉
            String st = only.style == null ? "" : only.style.toLowerCase(Locale.ROOT);
            boolean visual = st.contains("background") || st.contains("border") || st.contains("padding");
            boolean nestedChapters = kids.stream().anyMatch(k -> isGenericContainer(k) || isHeadingTag(k.tag));
            if (visual || !nestedChapters) break;
            top = new ArrayList<>(kids);
            ctx.report.warnings.add("已展开外层无样式包装容器。");
        }
        return top;
    }

    static boolean isHeadingTag(String tag) {
        return tag != null && tag.matches("h[1-6]");
    }

    static boolean isGenericContainer(DocNode n) {
        return n.tag != null && CONTAINER_TAGS.contains(n.tag);
    }

    // ------------------------------------------------------------------
    // 转换上下文
    // ------------------------------------------------------------------

    static class Ctx {
        ImportReport report;
        Path baseDir;
        ZipBundle zip;
        String docId;
        AssetStore assets;
        int nodeSeq = 0;
        int assetSeq = 0;
        final Map<String, String> hashToId = new LinkedHashMap<>();
        final Set<String> unknownTags = new LinkedHashSet<>();

        String nextNodeId() { return "n" + (++nodeSeq); }

        DocNode newNode(String tag) {
            DocNode n = new DocNode();
            n.id = nextNodeId();
            n.tag = tag;
            return n;
        }
    }

    // ------------------------------------------------------------------
    // DOM → 模型 转换（实例方法在 Ctx 上实现）
    // ------------------------------------------------------------------

    static class RunBuilder {
        final List<TextRun> runs = new ArrayList<>();
        final boolean pre;

        RunBuilder(boolean pre) { this.pre = pre; }

        void add(String text, Map<String, String> style, String href) {
            if (text == null || text.isEmpty()) return;
            if (!pre) text = text.replaceAll("[\\t\\n\\r ]+", " ");
            if (text.isEmpty()) return;
            String styleStr = style == null || style.isEmpty() ? null : InlineStyle.serialize(style);
            // 合并相邻同样式
            if (!runs.isEmpty()) {
                TextRun last = runs.get(runs.size() - 1);
                if (eq(last.style, styleStr) && eq(last.href, href)) {
                    last.text = last.text + text;
                    return;
                }
            }
            runs.add(new TextRun(styleStr, href, text));
        }

        boolean isEmpty() { return runs.isEmpty(); }
    }

    static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    /** 内联样式（规范化属性表）：标签语义 + style 属性合并。 */
    static final class InlineStyle {
        static final String[] ORDER = {
                "font-weight", "font-style", "text-decoration", "color", "background-color", "font-size",
                "font-family", "letter-spacing", "vertical-align", "line-height", "text-align", "white-space"
        };

        static Map<String, String> copy(Map<String, String> m) { return new LinkedHashMap<>(m); }

        static void applyTag(Map<String, String> m, String tag) {
            switch (tag) {
                case "strong", "b" -> m.put("font-weight", "700");
                case "em", "i", "cite", "var", "dfn" -> m.put("font-style", "italic");
                case "u", "ins" -> addDecoration(m, "underline");
                case "s", "strike", "del" -> addDecoration(m, "line-through");
                case "mark" -> m.put("background-color", "#ffef9e");
                case "small" -> m.put("font-size", "0.85em");
                case "big" -> m.put("font-size", "1.2em");
                case "sub" -> { m.put("vertical-align", "sub"); m.putIfAbsent("font-size", "0.75em"); }
                case "sup" -> { m.put("vertical-align", "super"); m.putIfAbsent("font-size", "0.75em"); }
                case "code", "tt", "kbd", "samp" -> m.put("font-family", "Consolas,'Courier New',monospace");
                default -> { }
            }
        }

        static void addDecoration(Map<String, String> m, String deco) {
            String cur = m.get("text-decoration");
            if (cur == null || cur.isEmpty() || "none".equals(cur)) m.put("text-decoration", deco);
            else if (!cur.contains(deco)) m.put("text-decoration", cur + " " + deco);
        }

        /** 把清洗后的 style 属性合并进 map（覆盖同名属性）。 */
        static void applyStyleAttr(Map<String, String> m, String sanitized) {
            if (sanitized == null || sanitized.isEmpty()) return;
            for (String decl : StyleSanitizer.splitDecls(sanitized)) {
                int idx = decl.indexOf(':');
                if (idx <= 0) continue;
                String p = decl.substring(0, idx).trim().toLowerCase(Locale.ROOT);
                String v = decl.substring(idx + 1).replace("!important", "").trim();
                if (v.isEmpty()) continue;
                if (p.equals("text-decoration")) {
                    if (v.contains("underline")) addDecoration(m, "underline");
                    if (v.contains("line-through")) addDecoration(m, "line-through");
                    if (v.equals("none")) m.put("text-decoration", "none");
                } else {
                    m.put(p, v);
                }
            }
        }

        static void applyFontAttrs(Map<String, String> m, Element el) {
            String color = el.attr("color").trim();
            if (!color.isEmpty() && color.matches("(?i)(#[0-9a-f]{3,8}|rgba?\\([0-9.,%\\s]+\\)|[a-z]+)")) m.put("color", color);
            String face = el.attr("face").trim();
            if (!face.isEmpty()) m.put("font-family", face.replace("\"", "'"));
            String size = el.attr("size").trim();
            String[] sizes = {"10px", "10px", "13px", "16px", "18px", "24px", "32px", "48px"};
            if (size.matches("[1-7]")) m.put("font-size", sizes[Integer.parseInt(size)]);
        }

        static String serialize(Map<String, String> m) {
            if (m == null || m.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            Set<String> done = new LinkedHashSet<>();
            for (String k : ORDER) {
                String v = m.get(k);
                if (v != null && !v.isEmpty()) { sb.append(k).append(':').append(v).append(';'); done.add(k); }
            }
            for (Map.Entry<String, String> e : m.entrySet()) {
                if (done.contains(e.getKey()) || e.getValue() == null || e.getValue().isEmpty()) continue;
                sb.append(e.getKey()).append(':').append(e.getValue()).append(';');
            }
            return sb.toString();
        }
    }

    static String sanitizeHref(String href) {
        if (href == null) return null;
        String h = href.trim();
        if (h.isEmpty()) return null;
        String low = h.toLowerCase(Locale.ROOT);
        if (low.startsWith("javascript:") || low.startsWith("vbscript:") || low.startsWith("data:")) return null;
        if (low.startsWith("http://") || low.startsWith("https://") || low.startsWith("mailto:") || low.startsWith("tel:") || low.startsWith("sms:")) {
            return h.length() > 2000 ? h.substring(0, 2000) : h;
        }
        if (low.startsWith("#")) return null;
        // 其它相对链接无法离线解析，保留为文本
        return null;
    }

    private static int repeatCount(Element el, String ch) {
        String t = el.wholeText().trim();
        int n = 0;
        for (int i = 0; i < t.length(); i++) if (t.charAt(i) == ch.charAt(0)) n++;
        return n;
    }

    // ------ 以下方法作为静态工具，接收 Ctx ------

    static List<DocNode> convertChildren(Ctx ctx, Element parent, boolean topLevel) {
        List<DocNode> out = new ArrayList<>();
        List<Node> inlineBuf = new ArrayList<>();
        boolean bodyRoot = parent.tagName().equals("body");
        for (Node child : parent.childNodes()) {
            if (child instanceof TextNode tn) {
                String t = tn.getWholeText();
                if (t.isBlank()) continue;
                inlineBuf.add(child);
            } else if (child instanceof Comment) {
                // 忽略注释
            } else if (child instanceof Element el) {
                String tag = el.normalName().toLowerCase(Locale.ROOT);
                if (DROPPED_TAGS.contains(tag)) {
                    ctx.report.drop(tag);
                    // <svg>/<canvas> 内含文本不作为正文
                    continue;
                }
                if (bodyRoot && topLevel && (tag.equals("aside") || tag.equals("nav"))) {
                    ctx.report.drop(tag);
                    ctx.report.warnings.add("已忽略页面导航 / 侧栏元素 <" + tag + ">。");
                    continue;
                }
                if (tag.equals("br") || tag.equals("img") || INLINE_TAGS.contains(tag)) {
                    inlineBuf.add(child);
                } else {
                    flushInline(ctx, inlineBuf, out);
                    convertBlock(ctx, el, out);
                }
            }
        }
        flushInline(ctx, inlineBuf, out);
        return out;
    }

    static void flushInline(Ctx ctx, List<Node> buf, List<DocNode> out) {
        if (buf.isEmpty()) return;
        List<Node> items = new ArrayList<>(buf);
        buf.clear();
        RunBuilder rb = new RunBuilder(false);
        boolean any = false;
        for (Node n : items) {
            if (n instanceof Element el && el.normalName().equalsIgnoreCase("img")) {
                // 先输出已累积文字
                DocNode leaf = textLeafFromRuns(ctx, "p", "", null, rb, false);
                if (leaf != null) out.add(leaf);
                rb = new RunBuilder(false);
                DocNode img = imageNode(ctx, el);
                if (img != null) out.add(img);
                any = true;
                continue;
            }
            collectInline(ctx, n, new LinkedHashMap<>(), null, rb);
        }
        DocNode leaf = textLeafFromRuns(ctx, "p", "", null, rb, false);
        if (leaf != null) out.add(leaf);
        if (!any && out.isEmpty()) {
            // nothing
        }
    }

    static DocNode textLeafFromRuns(Ctx ctx, String tag, String style, String orig, RunBuilder rb, boolean trimEdges) {
        List<TextRun> runs = rb.runs;
        if (runs.isEmpty()) return null;
        // 去首尾空白
        while (!runs.isEmpty()) {
            TextRun f = runs.get(0);
            String t = f.text.replaceFirst("^ +", "");
            if (t.isEmpty()) { runs.remove(0); continue; }
            f.text = t; break;
        }
        while (!runs.isEmpty()) {
            TextRun l = runs.get(runs.size() - 1);
            String t = l.text.replaceFirst(" +$", "");
            if (t.isEmpty()) { runs.remove(runs.size() - 1); continue; }
            l.text = t; break;
        }
        // 合并相邻同样式
        List<TextRun> merged = new ArrayList<>();
        for (TextRun r : runs) {
            if (r.text.isEmpty()) continue;
            if (!merged.isEmpty()) {
                TextRun last = merged.get(merged.size() - 1);
                if (eq(last.style, r.style) && eq(last.href, r.href)) { last.text += r.text; continue; }
            }
            merged.add(r);
        }
        if (merged.isEmpty()) return null;
        boolean allPlain = true;
        for (TextRun r : merged) if (!r.isPlain()) { allPlain = false; break; }
        DocNode node = ctx.newNode(tag);
        node.style = style == null ? "" : style;
        node.orig = orig == null ? node.style : orig;
        if (allPlain) {
            StringBuilder sb = new StringBuilder();
            for (TextRun r : merged) sb.append(r.text);
            node.text = sb.toString();
        } else {
            node.runs = merged;
        }
        return node;
    }

    /** 递归提取内联内容到 RunBuilder。 */
    static void collectInline(Ctx ctx, Node node, Map<String, String> inherited, String href, RunBuilder rb) {
        if (node instanceof TextNode tn) {
            rb.add(tn.getWholeText(), inherited, href);
            return;
        }
        if (!(node instanceof Element el)) return;
        String tag = el.normalName().toLowerCase(Locale.ROOT);
        if (tag.equals("br")) {
            // 换行：直接追加 "\n"（保留尾部/连续换行，不做空格折叠）
            String styleStr = inherited.isEmpty() ? null : InlineStyle.serialize(inherited);
            if (!rb.runs.isEmpty() && eq(rb.runs.get(rb.runs.size() - 1).style, styleStr) && eq(rb.runs.get(rb.runs.size() - 1).href, href)) {
                rb.runs.get(rb.runs.size() - 1).text += "\n";
            } else {
                rb.runs.add(new TextRun(styleStr, href, "\n"));
            }
            return;
        }
        if (tag.equals("img")) {
            // 内联图片在 flushInline 层处理；出现在这里说明嵌套在内联元素中，作为 alt 文本保留
            String alt = el.attr("alt");
            if (!alt.isBlank()) rb.add(alt, inherited, href);
            return;
        }
        if (DROPPED_TAGS.contains(tag)) { ctx.report.drop(tag); return; }
        Map<String, String> st = InlineStyle.copy(inherited);
        String newHref = href;
        if (INLINE_TAGS.contains(tag)) {
            InlineStyle.applyTag(st, tag);
            if (tag.equals("font")) InlineStyle.applyFontAttrs(st, el);
            String rawStyle = el.attr("style");
            if (!rawStyle.isBlank()) {
                String s = StyleSanitizer.sanitize(rawStyle);
                if (s.isEmpty() && !rawStyle.isBlank()) ctx.report.warnings.add("已从 <" + tag + "> 移除不安全的内联样式。");
                InlineStyle.applyStyleAttr(st, s);
            }
            if (tag.equals("a")) {
                String h = sanitizeHref(el.attr("href"));
                if (h != null) newHref = h;
            }
            for (Node c : el.childNodes()) collectInline(ctx, c, st, newHref, rb);
            return;
        }
        // 块级元素出现在内联提取中（例如 td 内的 <p>）：作为换行分隔并保留其内联文字
        if (!rb.runs.isEmpty()) {
            String styleStr = inherited.isEmpty() ? null : InlineStyle.serialize(inherited);
            if (!eq(rb.runs.get(rb.runs.size() - 1).style, styleStr) || !eq(rb.runs.get(rb.runs.size() - 1).href, href)) {
                rb.runs.add(new TextRun(styleStr, href, "\n"));
            } else {
                rb.runs.get(rb.runs.size() - 1).text += "\n";
            }
        }
        Map<String, String> st2 = InlineStyle.copy(inherited);
        String rs = StyleSanitizer.sanitize(el.attr("style"));
        InlineStyle.applyStyleAttr(st2, rs);
        for (Node c : el.childNodes()) collectInline(ctx, c, st2, newHref, rb);
        if (!rb.runs.isEmpty()) rb.runs.get(rb.runs.size() - 1).text += "\n";
    }

    /** 提取块元素的全部内联内容为 runs。 */
    static List<TextRun> extractRuns(Ctx ctx, Element el, boolean pre) {
        RunBuilder rb = new RunBuilder(pre);
        for (Node c : el.childNodes()) collectInline(ctx, c, new LinkedHashMap<>(), null, rb);
        return rb.runs;
    }

    static void convertBlock(Ctx ctx, Element el, List<DocNode> out) {
        String tag = el.normalName().toLowerCase(Locale.ROOT);
        if (DROPPED_TAGS.contains(tag)) { ctx.report.drop(tag); return; }
        String rawStyle = el.attr("style");
        String style = StyleSanitizer.sanitize(rawStyle);
        if (!rawStyle.isBlank() && !style.isEmpty() == false) ctx.report.warnings.add("已从 <" + tag + "> 移除不安全的内联样式。");
        String cls = sanitizeClass(el.attr("class"));

        if (tag.equals("img")) {
            DocNode img = imageNode(ctx, el);
            if (img != null) out.add(img);
            return;
        }
        if (tag.equals("hr")) {
            DocNode hr = ctx.newNode("hr");
            hr.style = style;
            if (cls != null) hr.setAttr("class", cls);
            out.add(hr);
            return;
        }
        if (tag.equals("table")) {
            DocNode t = convertTable(ctx, el);
            if (t != null) out.add(t);
            return;
        }
        if (TEXT_BLOCK_TAGS.contains(tag)) {
            convertTextBlock(ctx, el, tag, style, cls, out);
            return;
        }
        if (tag.equals("center")) {
            style = (style.isEmpty() ? "" : style) + "text-align:center;";
            convertContainer(ctx, el, "div", style, cls, out);
            return;
        }
        if (tag.equals("li")) {
            // 含块级子元素（嵌套列表、图片、段落）→ 容器；否则文本叶
            if (hasBlockChild(el)) {
                convertContainer(ctx, el, "li", style, cls, out);
            } else {
                convertTextBlock(ctx, el, "li", style, cls, out);
            }
            return;
        }
        if (tag.equals("blockquote")) {
            if (hasBlockChild(el)) convertContainer(ctx, el, "blockquote", style, cls, out);
            else convertTextBlock(ctx, el, "blockquote", style, cls, out);
            return;
        }
        if (CONTAINER_TAGS.contains(tag)) {
            String outTag = switch (tag) {
                case "article", "main", "header", "footer", "aside", "nav", "center", "address", "fieldset", "details", "dl" -> "div";
                default -> tag;
            };
            convertContainer(ctx, el, outTag, style, cls, out);
            return;
        }
        // 未知标签：按普通容器处理
        ctx.unknownTags.add(tag);
        convertContainer(ctx, el, "div", style, cls, out);
    }

    static boolean hasBlockChild(Element el) {
        for (Element c : el.children()) {
            String t = c.normalName().toLowerCase(Locale.ROOT);
            if (DROPPED_TAGS.contains(t) || INLINE_TAGS.contains(t) || t.equals("br") || t.equals("img")) continue;
            return true;
        }
        return false;
    }

    static void convertTextBlock(Ctx ctx, Element el, String tag, String style, String cls, List<DocNode> out) {
        boolean pre = tag.equals("pre") || (style != null && style.contains("white-space:pre"));
        List<TextRun> runs = extractRuns(ctx, el, pre);
        if (runs.isEmpty()) {
            // 含内联图片（如 p 内嵌 img）时拆出图片
            if (!el.select("img").isEmpty()) {
                splitInlineImages(ctx, el, style, cls, out);
            }
            return;
        }
        if (!el.select("img").isEmpty()) {
            // 文本块内含图片：先输出图片节点（保持顺序简单处理：文字 + 图片）
            splitInlineImages(ctx, el, style, cls, out);
            return;
        }
        DocNode node = pre ? plainPreNode(ctx, tag, style, cls, runs) : textLeafFromRuns(ctx, tag, style, style, fixRuns(runs), true);
        if (node != null) {
            if (cls != null) node.setAttr("class", cls);
            out.add(node);
        }
    }

    /** 整理 runs：保留 <br> 产生的换行，去除换行两侧的多余空格。 */
    static RunBuilder fixRuns(List<TextRun> runs) {
        RunBuilder rb = new RunBuilder(true) {
            @Override void add(String text, Map<String, String> style, String href) {}
        };
        for (TextRun r : runs) {
            TextRun c = r.copy();
            c.text = c.text.replace(" \n", "\n").replace("\n ", "\n");
            if (c.text.isEmpty()) continue;
            if (!rb.runs.isEmpty()) {
                TextRun last = rb.runs.get(rb.runs.size() - 1);
                if (eq(last.style, c.style) && eq(last.href, c.href)) { last.text += c.text; continue; }
            }
            rb.runs.add(c);
        }
        return rb;
    }

    static DocNode plainPreNode(Ctx ctx, String tag, String style, String cls, List<TextRun> runs) {
        DocNode node = ctx.newNode("pre");
        node.style = style == null ? "" : style;
        node.orig = node.style;
        StringBuilder sb = new StringBuilder();
        boolean plain = true;
        for (TextRun r : runs) { sb.append(r.text); if (!r.isPlain()) plain = false; }
        String text = sb.toString().replaceFirst("^\\n+", "").replaceFirst("\\n+$", "");
        if (text.isEmpty()) return null;
        if (plain) node.text = text; else node.runs = runs;
        if (cls != null) node.setAttr("class", cls);
        return node;
    }

    static void splitInlineImages(Ctx ctx, Element el, String style, String cls, List<DocNode> out) {
        for (Element img : el.select("img")) {
            DocNode n = imageNode(ctx, img);
            if (n != null) out.add(n);
        }
        String txt = el.text().trim();
        if (!txt.isEmpty()) {
            DocNode p = ctx.newNode("p");
            p.style = style == null ? "" : style;
            p.orig = p.style;
            p.text = txt;
            if (cls != null) p.setAttr("class", cls);
            out.add(p);
        }
    }

    static void convertContainer(Ctx ctx, Element el, String tag, String style, String cls, List<DocNode> out) {
        DocNode node = ctx.newNode(tag);
        node.style = style == null ? "" : style;
        if (cls != null) node.setAttr("class", cls);
        node.kids = convertChildren(ctx, el, false);
        boolean isSpacer = style != null && (style.contains("height") || style.contains("padding") || style.contains("background"));
        if (node.kids.isEmpty()) {
            if (isSpacer) out.add(node);
            return;
        }
        // 纯结构包装（单一子容器且自身无样式）→ 保留层级以不破坏 flex 等布局
        out.add(node);
    }

    static DocNode convertTable(Ctx ctx, Element table) {
        DocNode node = ctx.newNode("table");
        node.style = StyleSanitizer.sanitize(table.attr("style"));
        String cls = sanitizeClass(table.attr("class"));
        if (cls != null) node.setAttr("class", cls);
        node.kids = new ArrayList<>();
        // colgroup
        for (Element cg : table.children()) {
            if (cg.normalName().equalsIgnoreCase("colgroup")) {
                DocNode cgn = ctx.newNode("colgroup");
                for (Element col : cg.children()) {
                    if (col.normalName().equalsIgnoreCase("col")) {
                        DocNode cn = ctx.newNode("col");
                        String st = StyleSanitizer.sanitize(col.attr("style"));
                        String w = col.attr("width");
                        if (st.isEmpty() && w.matches("\\d+%?")) st = "width:" + w + (w.endsWith("%") ? ";" : "px;");
                        cn.style = st;
                        cgn.addKid(cn);
                    }
                }
                if (!cgn.kids.isEmpty()) node.addKid(cgn);
            }
        }
        Element implicitBody = null;
        for (Element child : table.children()) {
            String t = child.normalName().toLowerCase(Locale.ROOT);
            if (t.equals("caption")) { ctx.report.warnings.add("表格标题 <caption> 已忽略。"); continue; }
            if (t.equals("colgroup") || t.equals("col")) continue;
            if (t.equals("thead") || t.equals("tbody") || t.equals("tfoot")) {
                DocNode sec = ctx.newNode(t);
                sec.style = StyleSanitizer.sanitize(child.attr("style"));
                String sc = sanitizeClass(child.attr("class"));
                if (sc != null) sec.setAttr("class", sc);
                for (Element tr : child.children()) {
                    if (tr.normalName().equalsIgnoreCase("tr")) {
                        DocNode row = convertRow(ctx, tr);
                        if (!row.kidsOrEmpty().isEmpty()) sec.addKid(row);
                    }
                }
                if (!sec.kidsOrEmpty().isEmpty()) node.addKid(sec);
            } else if (t.equals("tr")) {
                if (implicitBody == null) {
                    implicitBody = new Element("tbody");
                    DocNode body = ctx.newNode("tbody");
                    body.style = "";
                    node.addKid(body);
                }
                DocNode row = convertRow(ctx, child);
                if (!row.kidsOrEmpty().isEmpty()) node.kids.get(node.kids.size() - 1).addKid(row);
            }
        }
        return node.kids.isEmpty() ? null : node;
    }

    static DocNode convertRow(Ctx ctx, Element tr) {
        DocNode row = ctx.newNode("tr");
        row.style = StyleSanitizer.sanitize(tr.attr("style"));
        String cls = sanitizeClass(tr.attr("class"));
        if (cls != null) row.setAttr("class", cls);
        for (Element cell : tr.children()) {
            String t = cell.normalName().toLowerCase(Locale.ROOT);
            if (!t.equals("td") && !t.equals("th")) continue;
            DocNode c = ctx.newNode(t);
            c.style = StyleSanitizer.sanitize(cell.attr("style"));
            c.orig = c.style;
            String cc = sanitizeClass(cell.attr("class"));
            if (cc != null) c.setAttr("class", cc);
            String cs = cell.attr("colspan"), rs = cell.attr("rowspan");
            if (cs.matches("\\d{1,2}") && Integer.parseInt(cs) > 1 && Integer.parseInt(cs) <= 50) c.setAttr("colspan", cs);
            if (rs.matches("\\d{1,2}") && Integer.parseInt(rs) > 1 && Integer.parseInt(rs) <= 50) c.setAttr("rowspan", rs);
            boolean pre = c.style.contains("white-space:pre");
            List<TextRun> runs = extractRuns(ctx, cell, pre);
            if (runs.isEmpty()) {
                c.text = "";
            } else {
                RunBuilder rb = fixRuns(runs);
                while (!rb.runs.isEmpty()) {
                    TextRun f = rb.runs.get(0);
                    String t2 = f.text.replaceFirst("^ +", "");
                    if (t2.isEmpty()) { rb.runs.remove(0); continue; }
                    f.text = t2; break;
                }
                while (!rb.runs.isEmpty()) {
                    TextRun l = rb.runs.get(rb.runs.size() - 1);
                    String t2 = l.text.replaceFirst(" +$", "");
                    if (t2.isEmpty()) { rb.runs.remove(rb.runs.size() - 1); continue; }
                    l.text = t2; break;
                }
                List<TextRun> merged = new ArrayList<>();
                for (TextRun r : rb.runs) {
                    if (r.text.isEmpty()) continue;
                    if (!merged.isEmpty()) {
                        TextRun last = merged.get(merged.size() - 1);
                        if (eq(last.style, r.style) && eq(last.href, r.href)) { last.text += r.text; continue; }
                    }
                    merged.add(r);
                }
                boolean plain = true;
                for (TextRun r : merged) if (!r.isPlain()) { plain = false; break; }
                if (merged.isEmpty()) c.text = "";
                else if (plain) {
                    StringBuilder sb = new StringBuilder();
                    for (TextRun r : merged) sb.append(r.text);
                    c.text = sb.toString();
                } else c.runs = merged;
            }
            row.addKid(c);
        }
        return row;
    }

    static String sanitizeClass(String cls) {
        if (cls == null) return null;
        String[] parts = cls.trim().split("\\s+");
        List<String> keep = new ArrayList<>();
        for (String p : parts) if (p.matches("[A-Za-z_][A-Za-z0-9_-]{0,40}")) keep.add(p);
        return keep.isEmpty() ? null : String.join(" ", keep);
    }

    // ------------------------------------------------------------------
    // 图片节点与资源解析
    // ------------------------------------------------------------------

    static DocNode imageNode(Ctx ctx, Element el) {
        String style = StyleSanitizer.sanitize(el.attr("style"));
        // 兼容 width/height 属性
        if (!style.contains("width") && el.hasAttr("width")) {
            String w = el.attr("width").trim();
            if (w.matches("\\d{1,4}")) {
                int px = Math.min(1200, Math.max(8, Integer.parseInt(w)));
                style = "display:block;width:" + px + "px;max-width:100%;height:auto;" + style;
            }
        }
        if (!style.contains("display")) style = "display:block;" + style;
        String alt = el.attr("alt");
        if (alt.length() > 300) alt = alt.substring(0, 300);
        String cls = sanitizeClass(el.attr("class"));

        String src = pickImageSrc(el);
        DocNode node = ctx.newNode("img");
        node.style = style;
        node.alt = alt;
        if (cls != null) node.setAttr("class", cls);
        if (src == null || src.isBlank()) {
            node.missing = true;
            node.missingName = "(空地址)";
            addMissing(ctx, node, "(空地址)", "missing-local");
            return node;
        }
        Resolved r = resolveImage(ctx, src);
        switch (r.kind) {
            case ASSET -> {
                node.pic = r.assetId;
                if (node.alt == null || node.alt.isEmpty()) node.alt = r.origName == null ? "" : r.origName;
            }
            case REMOTE -> {
                node.remoteSrc = r.remoteUrl;
                node.missing = true;
                node.missingName = r.origName;
                addMissing(ctx, node, r.origName, "remote");
            }
            case MISSING -> {
                node.missing = true;
                node.missingName = r.origName;
                addMissing(ctx, node, r.origName, "missing-local");
            }
            case UNSUPPORTED -> {
                node.missing = true;
                node.missingName = r.origName;
                addMissing(ctx, node, r.origName, r.reason == null ? "unsupported" : r.reason);
            }
        }
        return node;
    }

    static void addMissing(Ctx ctx, DocNode node, String name, String reason) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("nodeId", node.id);
        m.put("name", name == null ? "" : name);
        m.put("src", node.remoteSrc != null ? node.remoteSrc : (name == null ? "" : name));
        m.put("reason", reason);
        ctx.report.missingImages.add(m);
    }

    static String pickImageSrc(Element el) {
        String[] attrs = {"src", "data-src", "data-original", "data-lazy-src", "data-actualsrc", "_src", "data-url"};
        String first = null;
        for (String a : attrs) {
            String v = el.attr(a).trim();
            if (v.isEmpty()) continue;
            // 跳过 1x1 占位 gif/svg 的 data URI
            String low = v.toLowerCase(Locale.ROOT);
            if ((a.equals("src")) && low.startsWith("data:image/") && (low.startsWith("data:image/svg") || low.contains("r0lgod") || v.length() < 120)) {
                if (first == null) first = v;
                continue;
            }
            return v;
        }
        return first;
    }

    enum Kind { ASSET, REMOTE, MISSING, UNSUPPORTED }

    static class Resolved {
        Kind kind;
        String assetId;
        String remoteUrl;
        String origName;
        String reason;
    }

    static Resolved resolveImage(Ctx ctx, String rawSrc) {
        Resolved r = new Resolved();
        String src = rawSrc.trim();
        r.origName = shortName(src);
        String low = src.toLowerCase(Locale.ROOT);

        if (low.startsWith("data:")) {
            Matcher m = DATA_URI.matcher(src);
            if (!m.matches()) {
                r.kind = Kind.UNSUPPORTED; r.reason = "unsupported";
                return r;
            }
            try {
                byte[] bytes = Base64.getMimeDecoder().decode(m.group(2));
                return storeAsset(ctx, bytes, "embedded", null, r);
            } catch (IllegalArgumentException e) {
                r.kind = Kind.UNSUPPORTED; r.reason = "unsupported";
                return r;
            }
        }
        if (low.startsWith("http://") || low.startsWith("https://") || low.startsWith("//")) {
            r.kind = Kind.REMOTE;
            r.remoteUrl = low.startsWith("//") ? "https:" + src : src;
            return r;
        }
        byte[] bytes = null;
        String origin = "local";
        try {
            if (low.startsWith("file:")) {
                Path p = Path.of(URI.create(src.replace(" ", "%20")));
                if (Files.isRegularFile(p)) bytes = readLocalLimited(p);
                origin = "file";
            } else {
                String rel = src;
                if (rel.matches("^[A-Za-z]:[\\\\/].*")) {
                    Path p = Path.of(rel);
                    if (Files.isRegularFile(p)) bytes = readLocalLimited(p);
                    origin = "file";
                } else {
                    // 相对路径：优先 ZIP，其次 HTML 所在目录
                    String decoded = rel;
                    try { decoded = URLDecoder.decode(rel.replace("+", "%2B"), StandardCharsets.UTF_8); } catch (Exception ignored) { }
                    if (ctx.zip != null) {
                        bytes = ctx.zip.read(rel);
                        if (bytes == null && !decoded.equals(rel)) bytes = ctx.zip.read(decoded);
                        // 常见情况：HTML 在子目录内，图片路径相对 HTML 所在目录
                    }
                    if (bytes == null && ctx.baseDir != null) {
                        for (String cand : new String[]{rel, decoded}) {
                            Path p = ctx.baseDir.resolve(cand).normalize();
                            if (Files.isRegularFile(p)) { bytes = readLocalLimited(p); break; }
                        }
                    }
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            bytes = null;
        }
        if (bytes == null) {
            r.kind = Kind.MISSING;
            return r;
        }
        return storeAsset(ctx, bytes, origin, r.remoteUrl, r);
    }

    /** 读取本地图片前先检查大小，超过 32MB 上限直接拒绝，避免把超大文件整体读入内存。 */
    private static byte[] readLocalLimited(Path p) throws IOException {
        if (Files.size(p) > ImageUtil.MAX_IMAGE_BYTES) throw new IOException("图片超过 32MB 大小限制");
        return Files.readAllBytes(p);
    }

    static Resolved storeAsset(Ctx ctx, byte[] bytes, String origin, String sourceUrl, Resolved r) {
        String mime = ImageUtil.sniffMime(bytes);
        if (mime == null || !ImageUtil.isSupportedMime(mime)) {
            r.kind = Kind.UNSUPPORTED; r.reason = "unsupported";
            return r;
        }
        if (bytes.length > ImageUtil.MAX_IMAGE_BYTES) {
            r.kind = Kind.UNSUPPORTED; r.reason = "too-large";
            return r;
        }
        String hash = ImageUtil.sha256Hex(bytes);
        String existing = ctx.hashToId.get(hash);
        if (existing == null) existing = ctx.assets.idByHash(hash);
        if (existing != null) {
            r.kind = Kind.ASSET;
            r.assetId = existing;
            return r;
        }
        String id = "a" + (++ctx.assetSeq);
        AssetMeta meta = new AssetMeta();
        meta.id = id;
        meta.mime = mime;
        meta.size = bytes.length;
        int[] wh = ImageUtil.probe(bytes);
        meta.width = wh[0];
        meta.height = wh[1];
        meta.name = r.origName;
        meta.origName = r.origName;
        meta.origin = origin;
        if (sourceUrl != null) meta.sourceUrl = sourceUrl;
        meta.hash = hash;
        meta.file = "assets/" + id + "." + ImageUtil.extForMime(mime);
        ctx.assets.put(new Asset(meta, bytes));
        ctx.hashToId.put(hash, id);
        r.kind = Kind.ASSET;
        r.assetId = id;
        return r;
    }

    static String shortName(String src) {
        String s = src;
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        int hash = s.indexOf('#');
        if (hash >= 0) s = s.substring(0, hash);
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) s = s.substring(slash + 1);
        if (s.length() > 80) s = s.substring(0, 80);
        return s.isEmpty() ? "(图片)" : s;
    }
}
