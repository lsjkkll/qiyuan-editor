package cn.genesis.editor.model;

/** 内存中的图片资源（元数据 + 字节）。二进制只在保存 / 导出时写入磁盘或编码。 */
public class Asset {
    public AssetMeta meta;
    public byte[] data;

    public Asset(AssetMeta meta, byte[] data) {
        this.meta = meta;
        this.data = data;
    }
}
