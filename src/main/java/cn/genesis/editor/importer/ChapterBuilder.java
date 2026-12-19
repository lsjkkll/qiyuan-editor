package cn.genesis.editor.importer;

import cn.genesis.editor.model.DocNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 根据转换后的顶层节点自动生成章节结构（不针对任何特定文章硬编码）。
 * 规则：
 * - 开头的通栏图片 → 题图（cover）
 * - 含标题的 section/div 块 → 独立章节（章节节点即该块本身）
 * - h1-h6 标题 → 新章节起点
 * - 其余顶层块归入当前章节（无章节时创建包装章节）
 */
public class ChapterBuilder {

    public List<DocNode> build(List<DocNode> top, HtmlArticleImporter.Ctx ctx) {
        List<DocNode> chapters = new ArrayList<>();
        if (top == null || top.isEmpty()) return chapters;

        int i = 0;
        DocNode first = top.get(0);
        if (isCoverCandidate(first)) {
            DocNode cover = ctx.newNode("cover");
            cover.name = "题图";
            cover.style = "";
            cover.kids = new ArrayList<>();
            cover.addKid(first);
            chapters.add(cover);
            i = 1;
        }

        DocNode cur = null;
        for (; i < top.size(); i++) {
            DocNode n = top.get(i);
            boolean startsNew;
            if (HtmlArticleImporter.isHeadingTag(n.tag)) startsNew = true;
            else if (isSectionContainer(n)) startsNew = looksLikeChapter(n);
            else startsNew = false;

            if (startsNew) {
                if (isSectionContainer(n)) {
                    cur = n;
                    chapters.add(cur);
                } else {
                    cur = ctx.newNode("section");
                    cur.style = "";
                    cur.kids = new ArrayList<>();
                    cur.addKid(n);
                    chapters.add(cur);
                }
            } else {
                if (cur == null) {
                    cur = ctx.newNode("section");
                    cur.style = "";
                    cur.kids = new ArrayList<>();
                    chapters.add(cur);
                }
                cur.addKid(n);
            }
        }

        // 命名
        int idx = 0;
        for (DocNode ch : chapters) {
            if (ch.name == null || ch.name.isEmpty()) {
                if ("cover".equals(ch.tag)) ch.name = "题图";
                else {
                    String name = deriveName(ch.kidsOrEmpty());
                    if (name.isEmpty()) name = "第" + (idx + 1) + "节";
                    ch.name = name;
                }
            }
            idx++;
        }
        // 去掉空章节
        chapters.removeIf(c -> !"cover".equals(c.tag) && c.kidsOrEmpty().isEmpty());
        return chapters;
    }

    static boolean isCoverCandidate(DocNode n) {
        if ("img".equals(n.tag) && n.isImage()) return true;
        if (isSectionContainer(n)) {
            int[] counts = {0, 0}; // text, img
            count(n, counts);
            return counts[1] == 1 && counts[0] == 0 && n.kidsOrEmpty().size() <= 2;
        }
        return false;
    }

    static void count(DocNode n, int[] c) {
        if (n.isImage()) c[1]++;
        if (n.isTextLeaf()) c[0]++;
        for (DocNode k : n.kidsOrEmpty()) count(k, c);
    }

    static boolean isSectionContainer(DocNode n) {
        return n.tag != null && (n.tag.equals("section") || n.tag.equals("div") || n.tag.equals("article") || n.tag.equals("figure") || n.tag.equals("ul") || n.tag.equals("ol") || n.tag.equals("blockquote"));
    }

    static final java.util.regex.Pattern NUM_PREFIX = java.util.regex.Pattern.compile("^\\s*0?(\\d{1,2})\\s*[—–\\-·.、:：]\\s*");
    static final java.util.regex.Pattern NUM_SPACE = java.util.regex.Pattern.compile("^\\s*0(\\d)\\s+");

    static boolean looksLikeChapter(DocNode n) {
        if (findHeadingTag(n) != null) return true;
        DocNode firstText = firstTextLeaf(n);
        if (firstText != null) {
            String t = textOf(firstText).trim();
            String style = firstText.style == null ? "" : firstText.style.toLowerCase(Locale.ROOT);
            if (t.length() <= 30 && NUM_PREFIX.matcher(t).find()) return true;
            double fs = fontSize(style);
            if (t.length() <= 24 && (fs >= 20 || style.contains("font-weight:700") || style.contains("font-weight:600") || style.contains("font-weight:bold"))) return true;
        }
        return false;
    }

    static DocNode findHeadingTag(DocNode n) {
        if (HtmlArticleImporter.isHeadingTag(n.tag) && n.isTextLeaf()) return n;
        if (n.isImage()) return null;
        for (DocNode k : n.kidsOrEmpty()) {
            DocNode r = findHeadingTag(k);
            if (r != null) return r;
        }
        return null;
    }

    static DocNode firstTextLeaf(DocNode n) {
        if (n.isTextLeaf()) return n;
        if (n.isImage()) return null;
        for (DocNode k : n.kidsOrEmpty()) {
            DocNode r = firstTextLeaf(k);
            if (r != null) return r;
        }
        return null;
    }

    static String textOf(DocNode n) {
        if (n.text != null) return n.text;
        if (n.runs != null) {
            StringBuilder sb = new StringBuilder();
            for (var r : n.runs) sb.append(r.text);
            return sb.toString();
        }
        return "";
    }

    static double fontSize(String style) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("font-size\\s*:\\s*([0-9.]+)px").matcher(style);
        if (m.find()) {
            try { return Double.parseDouble(m.group(1)); } catch (Exception ignored) { }
        }
        return 0;
    }

    static String deriveName(List<DocNode> kids) {
        for (DocNode k : kids) {
            DocNode h = findHeadingTag(k);
            if (h != null) return cleanName(textOf(h));
        }
        // 找"标题样"的首个文字
        for (DocNode k : kids) {
            String[] found = {null};
            findHeadingLike(k, found);
            if (found[0] != null) return cleanName(found[0]);
        }
        // 回退：首个文字的前若干字
        for (DocNode k : kids) {
            DocNode t = firstTextLeaf(k);
            if (t != null) {
                String s = cleanName(textOf(t));
                if (s.length() > 14) s = s.substring(0, 14) + "…";
                return s;
            }
        }
        return "";
    }

    static void findHeadingLike(DocNode n, String[] out) {
        if (out[0] != null) return;
        if (n.isTextLeaf()) {
            String t = textOf(n).trim().replaceAll("\\s+", " ");
            String style = n.style == null ? "" : n.style.toLowerCase(Locale.ROOT);
            if (!t.isEmpty() && t.length() <= 26) {
                if (NUM_PREFIX.matcher(t).find()) { out[0] = t; return; }
                double fs = fontSize(style);
                if (fs >= 20 || style.contains("font-weight:700") || style.contains("font-weight:600") || style.contains("font-weight:bold")) {
                    out[0] = t;
                }
            }
            return;
        }
        if (n.isImage()) return;
        for (DocNode k : n.kidsOrEmpty()) {
            findHeadingLike(k, out);
            if (out[0] != null) return;
        }
    }

    public static String cleanName(String raw) {
        if (raw == null) return "";
        String s = raw.replace('\n', ' ').replace('\u00A0', ' ').replaceAll("\\s+", " ").trim();
        String stripped = NUM_PREFIX.matcher(s).replaceFirst("");
        if (stripped.equals(s)) stripped = NUM_SPACE.matcher(s).replaceFirst("");
        stripped = stripped.replaceAll("^[|｜·•\\-—–_\\s]+", "").trim();
        if (stripped.isEmpty()) stripped = s;
        if (stripped.length() > 24) stripped = stripped.substring(0, 24) + "…";
        return stripped;
    }
}
