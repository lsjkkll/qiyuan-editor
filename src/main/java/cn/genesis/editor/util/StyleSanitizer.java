package cn.genesis.editor.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 内联样式清洗：只保留排版相关的安全 CSS 声明，去除脚本 / 外部资源 / 定位覆盖等危险内容。
 * 导入的 HTML 视为不可信内容。
 */
public final class StyleSanitizer {
    private StyleSanitizer() {}

    /** 完全禁止的属性（含前缀匹配）。 */
    private static final Set<String> BLOCKED_PROPS = Set.of(
            "behavior", "-moz-binding", "content", "cursor", "pointer-events", "user-select",
            "-webkit-user-select", "z-index", "position", "animation", "animation-name", "animation-duration",
            "animation-delay", "animation-iteration-count", "animation-timing-function", "animation-fill-mode",
            "animation-direction", "animation-play-state", "transition", "transition-property",
            "transition-duration", "transition-delay", "transition-timing-function", "will-change",
            "clip-path", "-webkit-clip-path", "mask", "filter", "backdrop-filter", "perspective", "perspective-origin",
            "transform-style", "backface-visibility", "resize", "outline", "outline-offset", "outline-color",
            "outline-style", "outline-width", "caret-color", "quotes", "counter-reset", "counter-increment",
            "list-style-image", "page-break-before", "page-break-after", "shape-outside", "offset-path",
            "mix-blend-mode", "isolation", "touch-action", "scroll-behavior", "scroll-snap-type"
    );

    private static final int MAX_STYLE_LEN = 4000;

    /** 允许保留的属性名白名单模式（宽松：默认放行常见的文本/盒模型属性，阻断黑名单与危险值）。 */
    public static String sanitize(String style) {
        if (style == null) return "";
        String s = stripComments(style).trim();
        if (s.isEmpty()) return "";
        if (s.length() > MAX_STYLE_LEN) s = s.substring(0, MAX_STYLE_LEN);
        List<String> out = new ArrayList<>();
        for (String decl : splitDecls(s)) {
            int idx = decl.indexOf(':');
            if (idx <= 0) continue;
            String prop = decl.substring(0, idx).trim().toLowerCase(Locale.ROOT);
            String val = decl.substring(idx + 1).trim();
            if (prop.isEmpty() || val.isEmpty()) continue;
            if (!prop.matches("[a-z\\-]+")) continue;
            if (BLOCKED_PROPS.contains(prop) || prop.startsWith("animation-") || prop.startsWith("transition-")) continue;
            String lv = val.toLowerCase(Locale.ROOT);
            if (lv.contains("expression(") || lv.contains("javascript:") || lv.contains("vbscript:") || lv.contains("@import")
                    || lv.contains("behavior:") || lv.contains("-moz-binding") || lv.contains("</style")) continue;
            if (lv.contains("url(")) {
                // 只允许内嵌 data 图片，且不能含脚本类型
                if (!lv.matches("url\\(\\s*['\"]?data:image/(png|jpeg|jpg|gif|webp);base64,[a-z0-9+/=\\s]+['\"]?\\s*\\)")) continue;
            }
            if (lv.contains("\\") || val.chars().anyMatch(c -> c < 0x20 && c != '\t' && c != '\n')) continue;
            if ("position".equals(prop)) continue;
            out.add(prop + ":" + val);
        }
        return String.join(";", out) + (out.isEmpty() ? "" : ";");
    }

    /** 移除内联样式中的若干属性，返回新样式串。 */
    public static String stripProps(String style, String... props) {
        if (style == null || style.isEmpty()) return "";
        Set<String> drop = Set.of(props);
        List<String> out = new ArrayList<>();
        for (String decl : splitDecls(stripComments(style))) {
            int idx = decl.indexOf(':');
            if (idx <= 0) continue;
            String prop = decl.substring(0, idx).trim().toLowerCase(Locale.ROOT);
            if (drop.contains(prop)) continue;
            out.add(decl.trim());
        }
        return out.isEmpty() ? "" : String.join(";", out) + ";";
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
        return sb.toString();
    }

    /** 按分号拆分声明（忽略引号与括号内的分号）。 */
    public static List<String> splitDecls(String s) {
        List<String> list = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int depth = 0; char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                cur.append(c);
                if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"') { quote = c; cur.append(c); continue; }
            if (c == '(') depth++;
            else if (c == ')') depth = Math.max(0, depth - 1);
            if (c == ';' && depth == 0) {
                if (cur.length() > 0) list.add(cur.toString().trim());
                cur.setLength(0);
            } else cur.append(c);
        }
        if (cur.length() > 0) list.add(cur.toString().trim());
        return list;
    }
}
