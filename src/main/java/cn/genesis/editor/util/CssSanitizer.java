package cn.genesis.editor.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 轻量 CSS 清洗 / 作用域化工具（不依赖浏览器）：
 * - sanitize：去除 @import、脚本、外部 url、定位覆盖等；保留常规规则、@media、@keyframes。
 * - scope：把整份样式表限定到编辑器纸张 #paper 内，避免影响软件界面。
 */
public final class CssSanitizer {
    private CssSanitizer() {}

    private static final int MAX_CSS_LEN = 300_000;

    public static String sanitize(String css) {
        if (css == null) return "";
        String s = stripComments(css).trim();
        if (s.isEmpty()) return "";
        if (s.length() > MAX_CSS_LEN) s = s.substring(0, MAX_CSS_LEN);
        StringBuilder out = new StringBuilder();
        int i = 0, n = s.length();
        while (i < n) {
            int open = findNext(s, i, '{');
            if (open < 0) break;
            String prelude = s.substring(i, open).trim();
            int close = findMatchingBrace(s, open);
            if (close < 0) break;
            String body = s.substring(open + 1, close);
            i = close + 1;
            if (prelude.isEmpty()) continue;
            String pl = prelude.toLowerCase(Locale.ROOT);
            if (pl.startsWith("@")) {
                if (pl.startsWith("@media") || pl.startsWith("@supports")) {
                    String inner = sanitize(body);
                    if (!inner.isEmpty()) out.append(prelude).append('{').append(inner).append('}');
                } else if (pl.startsWith("@keyframes") || pl.startsWith("@-webkit-keyframes")) {
                    int kp = pl.indexOf("keyframes") + "keyframes".length();
                    String name = prelude.substring(kp).trim();
                    if (name.matches("[A-Za-z0-9_\\-]+") && !body.contains("url(") && !body.toLowerCase(Locale.ROOT).contains("expression")) {
                        out.append(prelude).append('{').append(sanitizeKeyframes(body)).append('}');
                    }
                } else if (pl.startsWith("@font-face")) {
                    // 仅保留内嵌 data 字体，外部字体一律丢弃（离线、安全）
                    String decls = StyleSanitizerLike.sanitizeFontFace(body);
                    if (decls != null) out.append(prelude).append('{').append(decls).append('}');
                }
                // @import / @charset / @namespace / @page 等丢弃
            } else {
                String sel = sanitizeSelector(prelude);
                if (sel.isEmpty()) continue;
                String decls = StyleSanitizer.sanitize(body);
                if (decls.isEmpty()) continue;
                out.append(sel).append('{').append(decls).append('}');
            }
        }
        return out.toString();
    }

    private static String sanitizeKeyframes(String body) {
        StringBuilder out = new StringBuilder();
        int i = 0, n = body.length();
        while (i < n) {
            int open = findNext(body, i, '{');
            if (open < 0) break;
            String prelude = body.substring(i, open).trim();
            int close = findMatchingBrace(body, open);
            if (close < 0) break;
            String decls = body.substring(open + 1, close);
            i = close + 1;
            if (prelude.matches("(?i)(from|to|\\d{1,3}(\\.\\d+)?%)")) {
                String sd = stripUrlDecls(decls);
                if (!sd.isEmpty()) out.append(prelude).append('{').append(sd).append('}');
            }
        }
        return out.toString();
    }

    private static String stripUrlDecls(String decls) {
        List<String> keep = new ArrayList<>();
        for (String d : StyleSanitizer.splitDecls(stripComments(decls))) {
            int idx = d.indexOf(':');
            if (idx <= 0) continue;
            String p = d.substring(0, idx).trim().toLowerCase(Locale.ROOT);
            String v = d.substring(idx + 1).trim().toLowerCase(Locale.ROOT);
            if (!p.matches("[a-z\\-]+")) continue;
            if (v.contains("url(") || v.contains("expression") || v.contains("javascript:")) continue;
            keep.add(d.trim());
        }
        return keep.isEmpty() ? "" : String.join(";", keep) + ";";
    }

    private static String sanitizeSelector(String sel) {
        if (sel.indexOf('{') >= 0 || sel.indexOf('}') >= 0) return "";
        String low = sel.toLowerCase(Locale.ROOT);
        if (low.contains("javascript:") || low.contains("expression") || low.contains("</")) return "";
        // 丢弃作用于 html/body 以外的怪异选择器不必；保留原样，仅压缩空白
        return sel.replaceAll("\\s+", " ").trim();
    }

    static String stripComments(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            int a = s.indexOf("/*", i);
            if (a < 0) { sb.append(s, i, s.length()); break; }
            sb.append(s, i, a);
            int b = s.indexOf("*/", a + 2);
            if (b < 0) break;
            i = b + 2;
        }
        return sb.toString().replace("<style", "").replace("</style", "");
    }

    /** 从 from 开始查找不在引号/括号内的目标字符。 */
    private static int findNext(String s, int from, char target) {
        char quote = 0;
        int depth = 0;
        for (int i = from; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) { if (c == quote) quote = 0; continue; }
            if (c == '\'' || c == '"') { quote = c; continue; }
            if (c == '(') depth++;
            else if (c == ')') depth = Math.max(0, depth - 1);
            else if (c == target && depth == 0) return i;
        }
        return -1;
    }

    private static int findMatchingBrace(String s, int open) {
        int depth = 0;
        char quote = 0;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) { if (c == quote) quote = 0; continue; }
            if (c == '\'' || c == '"') { quote = c; continue; }
            if (c == '{') depth++;
            else if (c == '}') { depth--; if (depth == 0) return i; }
        }
        return -1;
    }

    // ------------------------------------------------------------------
    // 作用域化：仅用于编辑器内部纸张
    // ------------------------------------------------------------------

    private static final Set<String> BODY_DROP_PROPS = Set.of(
            "background", "background-color", "background-image", "background-size", "background-position",
            "background-repeat", "background-attachment", "background-clip", "background-origin",
            "margin", "margin-top", "margin-right", "margin-bottom", "margin-left",
            "padding", "padding-top", "padding-right", "padding-bottom", "padding-left",
            "box-shadow", "max-width", "min-width", "min-height", "height", "width", "overflow",
            "overflow-x", "overflow-y", "border-radius", "display", "position"
    );

    /** 把导出样式表限定到编辑器 #paper 内。 */
    public static String scope(String css) {
        if (css == null || css.isBlank()) return "";
        String s = stripComments(css).trim();
        StringBuilder out = new StringBuilder();
        int i = 0, n = s.length();
        while (i < n) {
            int open = findNext(s, i, '{');
            if (open < 0) break;
            String prelude = s.substring(i, open).trim();
            int close = findMatchingBrace(s, open);
            if (close < 0) break;
            String body = s.substring(open + 1, close);
            i = close + 1;
            if (prelude.isEmpty()) continue;
            String pl = prelude.toLowerCase(Locale.ROOT);
            if (pl.startsWith("@")) {
                if (pl.startsWith("@media") || pl.startsWith("@supports")) {
                    out.append(prelude).append('{').append(scope(body)).append('}');
                } else if (pl.startsWith("@keyframes") || pl.startsWith("@-webkit-keyframes")) {
                    out.append(prelude).append('{').append(body).append('}');
                } else if (pl.startsWith("@font-face")) {
                    out.append(prelude).append('{').append(body).append('}');
                }
                continue;
            }
            List<String> parts = splitSelectors(prelude);
            List<String> scoped = new ArrayList<>();
            List<String> bodyOnlyDecls = new ArrayList<>();
            boolean anyNonBody = false, anyBody = false;
            for (String sel : parts) {
                String t = sel.trim();
                if (t.isEmpty()) continue;
                String tl = t.toLowerCase(Locale.ROOT);
                if (tl.equals("body") || tl.equals("html") || tl.equals(":root") || tl.equals("html body") || tl.equals("html, body")) {
                    anyBody = true;
                } else {
                    anyNonBody = true;
                    if (tl.startsWith("body ") || tl.startsWith("body>") || tl.startsWith("html body ")) {
                        scoped.add(t.replaceFirst("(?i)^(html\\s+)?body", "#paper"));
                    } else if (tl.startsWith("html ")) {
                        scoped.add(t.replaceFirst("(?i)^html", "#paper"));
                    } else {
                        scoped.add("#paper " + t);
                    }
                }
            }
            if (anyBody) {
                // body 级规则只继承字体/颜色/排版属性到 #paper；背景与边距由编辑器纸张控制
                String filtered = filterBodyDecls(body);
                if (!filtered.isEmpty()) bodyOnlyDecls.add(filtered);
            }
            if (anyNonBody && !scoped.isEmpty()) {
                out.append(String.join(",", scoped)).append('{').append(body).append('}');
            }
            if (!bodyOnlyDecls.isEmpty()) {
                out.append("#paper{").append(String.join("", bodyOnlyDecls)).append('}');
            }
        }
        return out.toString();
    }

    private static String filterBodyDecls(String body) {
        List<String> keep = new ArrayList<>();
        for (String d : StyleSanitizer.splitDecls(body)) {
            int idx = d.indexOf(':');
            if (idx <= 0) continue;
            String p = d.substring(0, idx).trim().toLowerCase(Locale.ROOT);
            if (BODY_DROP_PROPS.contains(p) || p.startsWith("background-") || p.startsWith("margin-") || p.startsWith("padding-")) continue;
            if ("font".equals(p)) {
                // font 简写可能包含字号/行高/字体族：保留
                keep.add(d.trim());
                continue;
            }
            keep.add(d.trim());
        }
        return keep.isEmpty() ? "" : String.join(";", keep) + ";";
    }

    private static List<String> splitSelectors(String prelude) {
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int depth = 0; char quote = 0;
        for (int i = 0; i < prelude.length(); i++) {
            char c = prelude.charAt(i);
            if (quote != 0) { cur.append(c); if (c == quote) quote = 0; continue; }
            if (c == '\'' || c == '"') { quote = c; cur.append(c); continue; }
            if (c == '(' || c == '[') depth++;
            else if (c == ')' || c == ']') depth = Math.max(0, depth - 1);
            if (c == ',' && depth == 0) { parts.add(cur.toString()); cur.setLength(0); }
            else cur.append(c);
        }
        parts.add(cur.toString());
        return parts;
    }

    /** @font-face 仅接受内嵌 data: 字体。 */
    static final class StyleSanitizerLike {
        static String sanitizeFontFace(String body) {
            List<String> keep = new ArrayList<>();
            boolean hasSrc = false;
            for (String d : StyleSanitizer.splitDecls(StyleSanitizer.stripComments(body))) {
                int idx = d.indexOf(':');
                if (idx <= 0) continue;
                String p = d.substring(0, idx).trim().toLowerCase(Locale.ROOT);
                String v = d.substring(idx + 1).trim();
                String lv = v.toLowerCase(Locale.ROOT);
                if (p.equals("src")) {
                    if (!lv.matches("url\\(\\s*['\"]?data:(font|application)/(woff2?|ttf|otf|octet-stream)[^)]*['\"]?\\s*\\)(\\s*format\\([^)]*\\))?(\\s*,\\s*url\\(\\s*['\"]?data:[^)]*\\s*\\)(\\s*format\\([^)]*\\))?)*"))
                        return null;
                    hasSrc = true;
                } else if (!Set.of("font-family", "font-style", "font-weight", "font-display", "unicode-range").contains(p)) {
                    continue;
                }
                keep.add(d.trim());
            }
            if (!hasSrc) return null;
            return String.join(";", keep) + ";";
        }
    }
}
