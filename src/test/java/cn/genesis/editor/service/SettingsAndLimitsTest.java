package cn.genesis.editor.service;

import cn.genesis.editor.storage.ProjectIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** 自包含单元测试（不依赖外部样本）：设置原子写入失败回滚、检查更新设置保留、导出质量百分数兼容、工程图片数量上限。 */
class SettingsAndLimitsTest {
    @TempDir
    Path tmp;

    @Test
    void settingsMergeRollsBackOnWriteFailure() throws Exception {
        Path data = tmp.resolve("data");
        Files.createDirectories(data);
        // 用非空目录占住 settings.json，使原子替换必然失败
        Path blocker = data.resolve("settings.json");
        Files.createDirectories(blocker);
        Files.writeString(blocker.resolve("x"), "x", StandardCharsets.UTF_8);
        AppPaths paths = AppPaths.forTest(data);
        SettingsService s = new SettingsService(paths);
        assertEquals(390, s.getInt("defaultWidth", 0));
        boolean ok = s.merge("{\"defaultWidth\":430,\"exportQuality\":0.75}");
        assertFalse(ok, "写入失败时 merge 必须返回 false");
        assertEquals(390, s.getInt("defaultWidth", 0), "写入失败后内存设置必须保持不变");
        assertEquals(0.92, s.getDouble("exportQuality", 0), 1e-9);
        // 恢复可写后重试成功，并且新实例能从磁盘读回全部设置（含检查更新相关键）
        try (var st = Files.walk(blocker)) {
            st.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.delete(p); } catch (IOException ignored) { } });
        }
        assertTrue(s.merge("{\"defaultWidth\":430,\"autosaveDelay\":4200,\"exportQuality\":0.75,\"autoCheckUpdate\":false,\"ignoredUpdateVersion\":\"9.9.9\"}"));
        SettingsService reloaded = new SettingsService(paths);
        assertEquals(430, reloaded.getInt("defaultWidth", 0));
        assertEquals(4200, reloaded.getInt("autosaveDelay", 0));
        assertEquals(0.75, reloaded.getDouble("exportQuality", 0), 1e-9);
        String info = reloaded.jsonWithInfo(data, "test");
        assertTrue(info.contains("\"autoCheckUpdate\":false"), "合并写入必须保留检查更新开关：" + info);
        assertTrue(info.contains("\"ignoredUpdateVersion\":\"9.9.9\""), "合并写入必须保留忽略版本记录：" + info);
        // 导出质量兼容百分数形式的旧值（85 → 0.85）
        assertTrue(s.merge("{\"exportQuality\":85}"));
        assertEquals(0.85, new SettingsService(paths).getDouble("exportQuality", 0), 1e-9);
        // 非法 JSON 不会破坏已有设置
        assertFalse(s.merge("not-json"));
        assertEquals(430, new SettingsService(paths).getInt("defaultWidth", 0));
    }

    @Test
    void projectLoadRejectsTooManyAssets() throws Exception {
        Path zipFile = tmp.resolve("too-many.geditor");
        StringBuilder assets = new StringBuilder();
        for (int i = 0; i < ProjectIO.MAX_ASSET_COUNT + 1; i++) {
            if (i > 0) assets.append(',');
            assets.append("{\"id\":\"a").append(i).append("\",\"file\":\"assets/a").append(i).append(".png\"}");
        }
        String manifest = "{\"format\":\"geditor\",\"formatVersion\":1,\"docId\":\"d1\",\"title\":\"t\",\"assets\":[" + assets + "]}";
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipFile), StandardCharsets.UTF_8)) {
            zos.putNextEntry(new ZipEntry("manifest.json"));
            zos.write(manifest.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("document.json"));
            zos.write("{\"docId\":\"d1\",\"chapters\":[]}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        IOException ex = assertThrows(IOException.class, () -> new ProjectIO().load(zipFile));
        assertTrue(ex.getMessage().contains("图片数量过多"), ex.getMessage());
    }
}
