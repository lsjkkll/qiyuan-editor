package cn.genesis.editor.service;

import cn.genesis.editor.util.IoUtil;
import cn.genesis.editor.util.Json;
import cn.genesis.editor.util.Log;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** 用户设置与最近打开文件记录（均为本地 JSON 文件）。 */
public final class SettingsService {
    private final Path file;
    private final Path recentsFile;
    private final ObjectNode settings = Json.obj();
    private final List<ObjectNode> recents = new ArrayList<>();

    public SettingsService(AppPaths paths) {
        this.file = paths.dataDir.resolve("settings.json");
        this.recentsFile = paths.dataDir.resolve("recents.json");
        settings.put("defaultWidth", 390);
        settings.put("autosaveDelay", 1000);
        settings.put("exportQuality", 0.92);
        settings.put("autoCheckUpdate", true);
        settings.put("author", "华东交通大学 Genesis 起源智能车队");
        load();
        loadRecents();
    }

    private void load() {
        try {
            if (Files.exists(file)) {
                JsonNode n = Json.treeOrNull(Files.readString(file, StandardCharsets.UTF_8));
                if (n != null && n.isObject()) n.fields().forEachRemaining(e -> settings.set(e.getKey(), e.getValue()));
            }
        } catch (Exception e) { Log.warn("读取设置失败：" + e.getMessage()); }
    }

    /** 合并写入设置：先原子写入磁盘，成功后才更新内存；写入失败返回 false 且内存设置保持不变。 */
    public synchronized boolean merge(String json) {
        JsonNode n = Json.treeOrNull(json);
        if (n == null || !n.isObject()) return false;
        ObjectNode next = settings.deepCopy();
        n.fields().forEachRemaining(e -> next.set(e.getKey(), e.getValue()));
        try {
            IoUtil.writeAtomic(file, Json.pretty(next).getBytes(StandardCharsets.UTF_8));
            settings.setAll(next);
            return true;
        } catch (Exception e) {
            Log.warn("保存设置失败：" + e.getMessage());
            return false;
        }
    }

    public void set(String key, Object value) {
        if (value instanceof String s) settings.put(key, s);
        else if (value instanceof Integer i) settings.put(key, i);
        else if (value instanceof Long l) settings.put(key, l);
        else if (value instanceof Double d) settings.put(key, d);
        else if (value instanceof Boolean b) settings.put(key, b);
        save();
    }

    public String getString(String key, String def) {
        JsonNode n = settings.get(key);
        return n != null && n.isTextual() ? n.asText() : def;
    }

    public int getInt(String key, int def) {
        JsonNode n = settings.get(key);
        return n != null && n.isNumber() ? n.asInt() : def;
    }

    /** 读取浮点设置（如 exportQuality=0.92）。兼容整数形式（旧版/手工编辑写入的 92 视为 92%）。 */
    public double getDouble(String key, double def) {
        JsonNode n = settings.get(key);
        if (n == null || !n.isNumber()) return def;
        double v = n.asDouble();
        if (v > 1.0 && v <= 100.0) v = v / 100.0;   // 兼容按百分数保存的情况
        if (v <= 0) return def;
        return Math.min(1.0, v);
    }

    private synchronized void save() {
        try { IoUtil.writeAtomic(file, Json.pretty(settings).getBytes(StandardCharsets.UTF_8)); }
        catch (Exception e) { Log.warn("保存设置失败：" + e.getMessage()); }
    }

    /** 返回给 JS 的设置（附 dataDir、appVersion）。 */
    public synchronized String jsonWithInfo(Path dataDir, String version) {
        ObjectNode o = settings.deepCopy();
        o.put("dataDir", dataDir.toAbsolutePath().toString());
        o.put("appVersion", version);
        return Json.write(o);
    }

    // ---------------- 最近打开 ----------------
    private void loadRecents() {
        recents.clear();
        try {
            if (Files.exists(recentsFile)) {
                JsonNode a = Json.treeOrNull(Files.readString(recentsFile, StandardCharsets.UTF_8));
                if (a != null && a.isArray()) a.forEach(n -> { if (n.isObject()) recents.add((ObjectNode) n); });
            }
        } catch (Exception e) { Log.warn("读取最近文件失败：" + e.getMessage()); }
    }

    private void saveRecents() {
        ArrayNode a = Json.arr();
        recents.forEach(a::add);
        try { IoUtil.writeAtomic(recentsFile, Json.write(a).getBytes(StandardCharsets.UTF_8)); }
        catch (Exception e) { Log.warn("保存最近文件失败：" + e.getMessage()); }
    }

    public synchronized void addRecent(Path path, String name) {
        if (path == null) return;
        String p = path.toAbsolutePath().toString();
        recents.removeIf(r -> p.equals(r.path("path").asText("")));
        ObjectNode o = Json.obj();
        o.put("path", p);
        o.put("name", name != null && !name.isBlank() ? name : path.getFileName().toString());
        o.put("dir", path.toAbsolutePath().getParent() != null ? path.toAbsolutePath().getParent().toString() : "");
        o.put("ts", System.currentTimeMillis());
        recents.add(0, o);
        while (recents.size() > 15) recents.remove(recents.size() - 1);
        saveRecents();
    }

    public synchronized String recentsJson() {
        ArrayNode a = Json.arr();
        int n = 0;
        for (ObjectNode r : recents) {
            String p = r.path("path").asText("");
            if (!p.isBlank() && !Files.exists(Path.of(p))) continue;
            a.add(r);
            if (++n >= 12) break;
        }
        return Json.write(a);
    }

    public synchronized void removeRecent(String path) {
        recents.removeIf(r -> r.path("path").asText("").equals(path));
        saveRecents();
    }
}
