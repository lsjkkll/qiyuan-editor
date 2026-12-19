package cn.genesis.editor.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.ArrayList;
import java.util.List;

/** 工程文件 manifest.json。 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ProjectManifest {
    public static final String FORMAT = "geditor";
    public static final int FORMAT_VERSION = 1;

    public String format = FORMAT;
    public int formatVersion = FORMAT_VERSION;
    public String app = "Genesis Editor";
    public String appVersion = "1.0.1";
    public String docId;
    public String title;
    public String createdAt;
    public String updatedAt;
    /** 唯一可信数据来源。 */
    public String authoritative = "document.json";
    public String thumbnail = "preview/thumbnail.png";
    public List<AssetMeta> assets = new ArrayList<>();
    /** 来源描述（导入自哪个文件、导入时间）。 */
    public String sourceFile;
    public String sourceType;
    public String importedAt;
}
