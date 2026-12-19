package cn.genesis.editor.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.ArrayList;
import java.util.List;

/** 文章模型根：唯一可信的文章数据（document.json）。 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ArticleDocument {
    /** 模型版本号（用于后续升级迁移）。 */
    public int version = 1;
    public String docId;
    public String title = "";
    /** 正文段落默认样式（旧版原型 bodyStyle，用于"重置样式"与新建段落）。 */
    public String bodyStyle;
    /** 导出与编辑器共用的样式表（未加作用域前缀；编辑器内由 CssScoper 加 #paper 前缀）。 */
    public String exportCss;
    public List<DocNode> chapters = new ArrayList<>();

    public ArticleDocument() {}

    public int textCount() {
        int[] c = {0};
        for (DocNode ch : chapters) walk(ch, n -> { if (n.isTextLeaf()) c[0]++; });
        return c[0];
    }

    public int imageCount() {
        int[] c = {0};
        for (DocNode ch : chapters) walk(ch, n -> { if (n.isImage()) c[0]++; });
        return c[0];
    }

    public static void walk(DocNode n, java.util.function.Consumer<DocNode> fn) {
        if (n == null) return;
        fn.accept(n);
        if (n.kids != null) for (DocNode k : n.kids) walk(k, fn);
    }
}
