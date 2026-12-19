package cn.genesis.editor.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 文章树节点（与前端 JS 内核的模型一一对应）。
 *
 * 节点类型：
 * - 容器节点：有 kids（section/div/table/thead/tbody/tr/ul/ol/li/blockquote/figure 等）
 * - 纯文本叶节点：有 text（legacy 原型兼容：p/th/td 等）
 * - 富文本叶节点：有 runs（局部样式 / 内联元素，P1 起使用）
 * - 图片节点：有 pic（资源 id），alt 为说明
 * - 章节节点：name 非空（覆盖题图时为 cover 特殊标签）
 * - 空元素：hr 等
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class DocNode {
    public String id;
    public String tag;
    /** 章节名（仅章节根节点）。 */
    public String name;
    public String style;
    /** 纯文本内容（与 runs 互斥）。 */
    public String text;
    /** 富文本内联片段（与 text 互斥）。 */
    public List<TextRun> runs;
    public List<DocNode> kids;
    /** 图片资源 id。 */
    public String pic;
    public String alt;
    /** 白名单属性：class、colspan、rowspan、href 等。 */
    public Map<String, String> attrs;
    /** 原文原始样式（重置样式用）。 */
    public String orig;
    /** 未本地化的网络图片地址（等待用户授权下载）。 */
    public String remoteSrc;
    /** 缺失图片占位标记。 */
    public Boolean missing;
    /** 缺失图片的原始引用名。 */
    public String missingName;
    /** 非破坏性裁剪/旋转参数：{"l":0.1,"t":0.0,"r":0.1,"b":0.0,"rot":90}（派生资源方式时仅记录来源）。 */
    public String crop;
    /** 派生图片的原始资源 id（裁剪/旋转/压缩后保留原图以便恢复）。 */
    public String origPic;

    public DocNode() {}

    public static DocNode of(String tag) {
        DocNode n = new DocNode();
        n.tag = tag;
        return n;
    }

    @JsonIgnore
    public boolean isTextLeaf() { return text != null || runs != null; }
    @JsonIgnore
    public boolean isImage() { return pic != null || remoteSrc != null || Boolean.TRUE.equals(missing); }
    @JsonIgnore
    public boolean hasKids() { return kids != null; }

    public List<DocNode> kidsOrEmpty() {
        return kids == null ? List.of() : kids;
    }

    public void addKid(DocNode k) {
        if (kids == null) kids = new ArrayList<>();
        kids.add(k);
    }

    public void setAttr(String k, String v) {
        if (v == null) {
            if (attrs != null) attrs.remove(k);
            return;
        }
        if (attrs == null) attrs = new LinkedHashMap<>();
        attrs.put(k, v);
    }

    public String attr(String k) {
        return attrs == null ? null : attrs.get(k);
    }

    public DocNode copy() {
        DocNode n = new DocNode();
        n.id = id; n.tag = tag; n.name = name; n.style = style; n.text = text; n.pic = pic; n.alt = alt;
        n.orig = orig; n.remoteSrc = remoteSrc; n.missing = missing; n.missingName = missingName;
        n.crop = crop; n.origPic = origPic;
        if (runs != null) { n.runs = new ArrayList<>(); for (TextRun r : runs) n.runs.add(r.copy()); }
        if (kids != null) { n.kids = new ArrayList<>(); for (DocNode k : kids) n.kids.add(k.copy()); }
        if (attrs != null) n.attrs = new LinkedHashMap<>(attrs);
        return n;
    }
}
