package cn.genesis.editor.service;

import cn.genesis.editor.util.ImageUtil;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 已打开文档会话注册表；同时为 genesis:// 自定义协议提供图片与缩略图字节。 */
public final class SessionRegistry {
    private final Map<String, DocSession> sessions = new ConcurrentHashMap<>();

    public DocSession get(String docId) {
        return docId == null ? null : sessions.get(docId);
    }

    public DocSession getOrCreate(String docId) {
        return sessions.computeIfAbsent(docId, DocSession::new);
    }

    public void put(DocSession s) {
        sessions.put(s.docId, s);
    }

    public void remove(String docId) {
        if (docId != null) sessions.remove(docId);
    }

    public java.util.Collection<DocSession> all() {
        return sessions.values();
    }

    public byte[] assetBytes(String docId, String assetId) {
        DocSession s = get(docId);
        return s == null ? null : s.store.bytes(assetId);
    }

    public byte[] thumbBytes(String docId, String assetId) {
        DocSession s = get(docId);
        if (s == null) return null;
        synchronized (s.thumbCache) {
            byte[] cached = s.thumbCache.get(assetId);
            if (cached != null) return cached;
        }
        byte[] src = s.store.bytes(assetId);
        if (src == null) return null;
        byte[] th = null;
        try { th = ImageUtil.thumbnail(src, 240); } catch (Exception ignored) { }
        if (th == null) th = src;
        synchronized (s.thumbCache) {
            if (s.thumbCache.size() > 600) s.thumbCache.clear();
            s.thumbCache.put(assetId, th);
        }
        return th;
    }
}
