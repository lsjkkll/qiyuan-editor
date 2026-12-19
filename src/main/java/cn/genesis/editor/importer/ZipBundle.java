package cn.genesis.editor.importer;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * ZIP 压缩包只读访问：不落盘解压，路径规范化校验（防 Zip Slip），限制条目数量与体积。
 */
public class ZipBundle implements Closeable {
    public static final int MAX_ENTRIES = 5000;
    public static final long MAX_ENTRY_BYTES = 64L * 1024 * 1024;
    public static final long MAX_TOTAL_BYTES = 800L * 1024 * 1024;

    private final ZipFile zip;
    private final Map<String, ZipEntry> index = new HashMap<>();
    private final List<String> warnings = new ArrayList<>();

    public ZipBundle(Path file) throws IOException {
        ZipFile z;
        try {
            z = new ZipFile(file.toFile(), StandardCharsets.UTF_8);
            if (!looksClean(z)) { z.close(); z = new ZipFile(file.toFile(), Charset.forName("GBK")); }
        } catch (IllegalArgumentException | IOException e) {
            try { z = new ZipFile(file.toFile(), Charset.forName("GBK")); }
            catch (Exception e2) { throw new IOException("无法读取 ZIP 压缩包: " + e.getMessage()); }
        }
        this.zip = z;
        indexEntries();
    }

    private boolean looksClean(ZipFile z) {
        Enumeration<? extends ZipEntry> en = z.entries();
        int count = 0;
        while (en.hasMoreElements() && count < 500) {
            ZipEntry e = en.nextElement();
            count++;
            String n = e.getName();
            if (n.indexOf('\uFFFD') >= 0) return false;
        }
        return true;
    }

    private static boolean isAscii(String s) {
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) > 127) return false;
        return true;
    }

    private void indexEntries() {
        Enumeration<? extends ZipEntry> en = zip.entries();
        int count = 0;
        long total = 0;
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            if (++count > MAX_ENTRIES) { warnings.add("ZIP 内文件数量超过上限，多余条目已忽略。"); break; }
            if (e.isDirectory()) continue;
            String norm = normalize(e.getName());
            if (norm == null) { warnings.add("已忽略不安全的 ZIP 路径: " + e.getName()); continue; }
            if (e.getSize() > MAX_ENTRY_BYTES) { warnings.add("ZIP 内文件过大已忽略: " + e.getName()); continue; }
            total += Math.max(0, e.getSize());
            if (total > MAX_TOTAL_BYTES) { warnings.add("ZIP 解压总大小超过上限，剩余文件已忽略。"); break; }
            index.putIfAbsent(norm, e);
            // 同时以小写建立索引，兼容大小写差异
            index.putIfAbsent(norm.toLowerCase(Locale.ROOT), e);
        }
    }

    /** 规范化路径：统一斜杠、解析 ./ 与 ../，拒绝越界路径与绝对路径。 */
    public static String normalize(String path) {
        if (path == null) return null;
        String p = path.replace('\\', '/');
        if (p.startsWith("/") || p.matches("^[A-Za-z]:/.*")) return null;
        List<String> parts = new ArrayList<>();
        for (String seg : p.split("/")) {
            if (seg.isEmpty() || seg.equals(".")) continue;
            if (seg.equals("..")) {
                if (parts.isEmpty()) return null;
                parts.remove(parts.size() - 1);
            } else parts.add(seg);
        }
        return String.join("/", parts);
    }

    public List<String> names() {
        List<String> l = new ArrayList<>();
        for (Map.Entry<String, ZipEntry> e : index.entrySet()) if (e.getKey().equals(e.getValue().getName())) l.add(e.getKey());
        return l;
    }

    public List<String> warnings() { return warnings; }

    /** 按相对路径读取（返回 null 表示不存在）。 */
    public byte[] read(String relPath) throws IOException {
        String norm = normalize(relPath);
        if (norm == null) return null;
        ZipEntry e = index.get(norm);
        if (e == null) e = index.get(norm.toLowerCase(Locale.ROOT));
        if (e == null) return null;
        try (InputStream in = zip.getInputStream(e)) {
            byte[] data = in.readNBytes((int) MAX_ENTRY_BYTES + 1);
            if (data.length > MAX_ENTRY_BYTES) throw new IOException("ZIP 条目过大: " + relPath);
            return data;
        }
    }

    public boolean contains(String relPath) {
        String norm = normalize(relPath);
        if (norm == null) return false;
        return index.containsKey(norm) || index.containsKey(norm.toLowerCase(Locale.ROOT));
    }

    @Override public void close() throws IOException { zip.close(); }
}
