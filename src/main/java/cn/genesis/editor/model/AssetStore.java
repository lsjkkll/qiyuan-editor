package cn.genesis.editor.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 单篇文档的图片资源表（线程安全：WebView 的 genesis:// 资源线程会并发读取）。 */
public class AssetStore {
    private final Map<String, Asset> assets = new ConcurrentHashMap<>();
    private final Map<String, String> hashIndex = new ConcurrentHashMap<>();

    public void put(Asset a) {
        assets.put(a.meta.id, a);
        if (a.meta.hash != null) hashIndex.putIfAbsent(a.meta.hash, a.meta.id);
    }

    public Asset get(String id) { return id == null ? null : assets.get(id); }
    public byte[] bytes(String id) { Asset a = get(id); return a == null ? null : a.data; }
    public AssetMeta meta(String id) { Asset a = get(id); return a == null ? null : a.meta; }
    public boolean contains(String id) { return id != null && assets.containsKey(id); }
    public int size() { return assets.size(); }
    public Collection<Asset> all() { return assets.values(); }

    public List<AssetMeta> metas() {
        List<AssetMeta> list = new ArrayList<>();
        for (Asset a : assets.values()) list.add(a.meta.copy());
        return list;
    }

    /** 按 hash 查重，返回已有资源 id 或 null。 */
    public String idByHash(String hash) { return hash == null ? null : hashIndex.get(hash); }

    /** 用已有元数据重建索引（从工程文件读取时）。 */
    public static AssetStore from(List<Asset> list) {
        AssetStore s = new AssetStore();
        if (list != null) for (Asset a : list) s.put(a);
        return s;
    }

    /** 记录资源元数据顺序（保存时按文章出现顺序排序由调用方处理）。 */
    public Map<String, AssetMeta> metaMap() {
        Map<String, AssetMeta> m = new LinkedHashMap<>();
        for (Asset a : assets.values()) m.put(a.meta.id, a.meta.copy());
        return m;
    }
}
