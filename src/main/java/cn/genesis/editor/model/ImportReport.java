package cn.genesis.editor.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** HTML 导入结果报告：明确告知用户哪些内容无法还原、哪些图片缺失。 */
public class ImportReport {
    /** legacy | html | zip | project | fragment */
    public String mode = "html";
    public String sourceFile;
    public String title = "";
    public int chapters;
    public int textCount;
    public int imageCount;
    public int assetCount;
    /** 缺失 / 未本地化图片：{name, src, reason(missing-local|remote|unsupported|too-large), nodeId} */
    public List<Map<String, String>> missingImages = new ArrayList<>();
    /** 已忽略的不兼容元素统计，如 {"script": 2, "iframe": 1} */
    public Map<String, Integer> dropped = new java.util.LinkedHashMap<>();
    /** 用户可读的提示信息。 */
    public List<String> warnings = new ArrayList<>();
    /** 是否能打开。 */
    public boolean ok = true;
    public String error;

    public void drop(String tag) {
        dropped.merge(tag, 1, Integer::sum);
    }
}
