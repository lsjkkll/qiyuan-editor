package cn.genesis.editor.service;

import cn.genesis.editor.model.AssetStore;
import cn.genesis.editor.model.ProjectManifest;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** 一个已打开文档的宿主侧会话：图片资源仓库、工程文件信息、草稿写入状态、缩略图缓存。 */
public final class DocSession {
    public final String docId;
    /** 当前工程文件绑定的持久归属标识（与打开它的文件路径一一对应；另存为到新文件时会分叉出新标识）。 */
    public volatile String fileId;
    public final AssetStore store = new AssetStore();
    public final Object lock = new Object();
    public volatile String title = "";
    public volatile Path filePath;
    public volatile String sourceType = "blank";
    public volatile ProjectManifest manifest;
    public final long createdAt = System.currentTimeMillis();
    /** 已写入草稿目录的资源 id，避免自动保存时重复写大文件。 */
    public final Set<String> draftAssets = new HashSet<>();
    public final Map<String, byte[]> thumbCache = new HashMap<>();

    public DocSession(String docId) {
        this.docId = docId;
    }
}
