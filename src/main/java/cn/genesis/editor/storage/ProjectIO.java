package cn.genesis.editor.storage;

import cn.genesis.editor.model.ArticleDocument;
import cn.genesis.editor.model.Asset;
import cn.genesis.editor.model.AssetMeta;
import cn.genesis.editor.model.AssetStore;
import cn.genesis.editor.model.DocNode;
import cn.genesis.editor.model.ProjectManifest;
import cn.genesis.editor.util.Ids;
import cn.genesis.editor.util.ImageUtil;
import cn.genesis.editor.util.IoUtil;
import cn.genesis.editor.util.Json;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * 独立工程文件（.geditor，ZIP 容器）读写。
 *
 * 容器结构：
 *   manifest.json      容器元数据与资源清单（含格式版本号）
 *   document.json      唯一可信的文章数据（结构、文字、样式、资源引用）
 *   article.html       派生快照（只读参考，不参与再次打开）
 *   styles/article.css 导出样式
 *   assets/…           图片资源
 *   preview/thumbnail.png 缩略图
 */
public class ProjectIO {
    public static final long MAX_DOC_JSON = 64L * 1024 * 1024;

    public static class LoadedProject {
        public ProjectManifest manifest;
        public ArticleDocument doc;
        public AssetStore assets;
        public List<String> warnings = new ArrayList<>();
        public Path file;
    }

    /** 读取工程文件；任何异常都抛出且不修改原文件。 */
    public LoadedProject load(Path file) throws IOException {
        if (!Files.isRegularFile(file)) throw new IOException("文件不存在：" + file);
        LoadedProject lp = new LoadedProject();
        lp.file = file;
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            ZipEntry mf = zip.getEntry("manifest.json");
            if (mf == null) throw new IOException("不是有效的起源图文工程文件（缺少 manifest.json）。");
            ProjectManifest manifest = Json.read(readEntry(zip, mf, 4 * 1024 * 1024), ProjectManifest.class);
            if (!ProjectManifest.FORMAT.equals(manifest.format)) throw new IOException("不支持的文件格式：" + manifest.format);
            if (manifest.formatVersion > ProjectManifest.FORMAT_VERSION) {
                throw new IOException("该工程由更新版本的起源图文编辑器创建（格式版本 " + manifest.formatVersion + "），当前版本无法打开。请升级软件后再试。原始文件未被修改。");
            }
            ZipEntry de = zip.getEntry("document.json");
            if (de == null) throw new IOException("工程文件缺少 document.json。");
            ArticleDocument doc = Json.read(readEntry(zip, de, MAX_DOC_JSON), ArticleDocument.class);
            if (doc.chapters == null) doc.chapters = new ArrayList<>();
            if (doc.docId == null || doc.docId.isEmpty()) doc.docId = manifest.docId != null ? manifest.docId : Ids.docId();
            AssetStore store = new AssetStore();
            if (manifest.assets != null) {
                for (AssetMeta meta : manifest.assets) {
                    if (meta == null || meta.id == null || meta.file == null) continue;
                    String path = cn.genesis.editor.importer.ZipBundle.normalize(meta.file);
                    if (path == null) { lp.warnings.add("已忽略不安全的资源路径：" + meta.file); continue; }
                    ZipEntry ae = zip.getEntry(path);
                    if (ae == null) { lp.warnings.add("工程内缺少图片资源：" + meta.file); continue; }
                    byte[] data = readEntryBytes(zip, ae, 128L * 1024 * 1024);
                    meta.file = path;
                    if (meta.size == 0) meta.size = data.length;
                    store.put(new Asset(meta, data));
                }
            }
            lp.manifest = manifest;
            lp.doc = doc;
            lp.assets = store;
        }
        return lp;
    }

    private static String readEntry(ZipFile zip, ZipEntry e, long max) throws IOException {
        return new String(readEntryBytes(zip, e, max), StandardCharsets.UTF_8);
    }

    private static byte[] readEntryBytes(ZipFile zip, ZipEntry e, long max) throws IOException {
        try (InputStream in = zip.getInputStream(e)) {
            byte[] data = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, max + 1));
            if (data.length > max) throw new IOException("工程内条目过大：" + e.getName());
            return data;
        }
    }

    /**
     * 保存工程：写入同目录临时文件后原子替换。articleHtml 可为 null。
     * 保存失败时旧文件保持不变。
     */
    public void save(Path target, ArticleDocument doc, AssetStore store, String articleHtml, byte[] thumbnailPng,
                     ProjectManifest baseManifest, String articleCss) throws IOException {
        Path abs = target.toAbsolutePath();
        if (abs.getParent() != null) Files.createDirectories(abs.getParent());
        ProjectManifest manifest = new ProjectManifest();
        if (baseManifest != null) {
            manifest.createdAt = baseManifest.createdAt;
            manifest.sourceFile = baseManifest.sourceFile;
            manifest.sourceType = baseManifest.sourceType;
            manifest.importedAt = baseManifest.importedAt;
        }
        if (manifest.createdAt == null) manifest.createdAt = Ids.nowIso();
        manifest.updatedAt = Ids.nowIso();
        manifest.docId = doc.docId;
        manifest.title = doc.title;
        manifest.assets = orderedMetas(doc, store);
        manifest.thumbnail = thumbnailPng != null ? "preview/thumbnail.png" : null;

        // 先写临时文件
        Path tmp = abs.resolveSibling(abs.getFileName().toString() + ".tmp-" + Long.toHexString(System.nanoTime()));
        try {
            try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(tmp), StandardCharsets.UTF_8)) {
                put(zos, "manifest.json", Json.pretty(manifest).getBytes(StandardCharsets.UTF_8));
                put(zos, "document.json", Json.pretty(doc).getBytes(StandardCharsets.UTF_8));
                if (articleHtml != null) put(zos, "article.html", articleHtml.getBytes(StandardCharsets.UTF_8));
                String css = articleCss != null ? articleCss : doc.exportCss;
                if (css != null) put(zos, "styles/article.css", css.getBytes(StandardCharsets.UTF_8));
                for (AssetMeta meta : manifest.assets) {
                    Asset a = store.get(meta.id);
                    if (a == null) continue;
                    String path = cn.genesis.editor.importer.ZipBundle.normalize(meta.file);
                    if (path == null) continue;
                    put(zos, path, a.data);
                }
                if (thumbnailPng != null) put(zos, "preview/thumbnail.png", thumbnailPng);
            }
            try {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try { Files.deleteIfExists(tmp); } catch (IOException ignored) { }
        }
    }

    private static void put(ZipOutputStream zos, String name, byte[] data) throws IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTime(System.currentTimeMillis());
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    /** 按文章中首次出现的顺序排列资源，未引用的资源排在最后（保留以便撤销恢复）。 */
    private static List<AssetMeta> orderedMetas(ArticleDocument doc, AssetStore store) {
        Set<String> seen = new LinkedHashSet<>();
        for (DocNode ch : doc.chapters) collectPics(ch, seen);
        List<AssetMeta> list = new ArrayList<>();
        for (String id : seen) {
            Asset a = store.get(id);
            if (a != null) list.add(a.meta.copy());
        }
        for (AssetMeta m : store.metas()) if (!seen.contains(m.id)) list.add(m);
        return list;
    }

    private static void collectPics(DocNode n, Set<String> out) {
        if (n == null) return;
        if (n.pic != null) out.add(n.pic);
        if (n.origPic != null) out.add(n.origPic);
        if (n.kids != null) for (DocNode k : n.kids) collectPics(k, out);
    }

    /** 生成工程缩略图（取文章中第一张可用图片缩放）。无图片返回 null。 */
    public static byte[] makeThumbnail(ArticleDocument doc, AssetStore store) {
        String firstPic = null;
        for (DocNode ch : doc.chapters) {
            firstPic = findFirstPic(ch);
            if (firstPic != null) break;
        }
        if (firstPic == null) return null;
        Asset a = store.get(firstPic);
        if (a == null || a.data.length == 0) return null;
        return ImageUtil.thumbnail(a.data, 480);
    }

    private static String findFirstPic(DocNode n) {
        if (n == null) return null;
        if (n.pic != null) return n.pic;
        if (n.kids != null) for (DocNode k : n.kids) {
            String r = findFirstPic(k);
            if (r != null) return r;
        }
        return null;
    }
}
