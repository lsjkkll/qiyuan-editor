package cn.genesis.editor.model;

import com.fasterxml.jackson.annotation.JsonIgnore;

/** 文本叶节点内的一段内联文字（样式、链接）。style 为规范化后的内联 CSS 片段。 */
public class TextRun {
    public String style;
    public String href;
    public String text;

    public TextRun() {}

    public TextRun(String text) { this.text = text; }

    public TextRun(String style, String href, String text) {
        this.style = style;
        this.href = href;
        this.text = text;
    }

    @JsonIgnore
    public boolean isPlain() {
        return (style == null || style.isEmpty()) && (href == null || href.isEmpty());
    }

    public TextRun copy() {
        return new TextRun(style, href, text);
    }
}
