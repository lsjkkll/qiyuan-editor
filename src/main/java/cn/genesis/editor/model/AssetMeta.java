package cn.genesis.editor.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

/** 图片资源元数据（不含二进制）。 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AssetMeta {
    public String id;
    /** 工程 ZIP 内路径，如 assets/a01.jpg */
    public String file;
    public String mime;
    public int width;
    public int height;
    public long size;
    /** 来源描述名（原始文件名或引用名）。 */
    public String name;
    public String origName;
    /** embedded | local | file | remote | clipboard | library | derived | template */
    public String origin;
    /** 远程地址（origin=remote 时）。 */
    public String sourceUrl;
    /** SHA-256 前 16 字节十六进制，用于重复图片检查。 */
    public String hash;
    /** 派生资源的来源资源 id（裁剪、旋转、压缩后保留原图）。 */
    public String derivedFrom;
    /** 派生操作说明（crop/rotate/compress）。 */
    public String derivedOp;
    /** 素材库条目 id（origin=library 时）。 */
    public String libraryId;

    public AssetMeta copy() {
        AssetMeta m = new AssetMeta();
        m.id = id; m.file = file; m.mime = mime; m.width = width; m.height = height; m.size = size;
        m.name = name; m.origName = origName; m.origin = origin; m.sourceUrl = sourceUrl; m.hash = hash;
        m.derivedFrom = derivedFrom; m.derivedOp = derivedOp; m.libraryId = libraryId;
        return m;
    }
}
