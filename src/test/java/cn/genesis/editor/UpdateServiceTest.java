package cn.genesis.editor;

import cn.genesis.editor.service.UpdateService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

/** 更新检查逻辑的单元测试：版本比较与 GitHub Release JSON 解析（不访问网络）。 */
class UpdateServiceTest {

    @Test
    void compareVersions() {
        assertTrue(UpdateService.compareVersions("1.0.1", "1.0.0") > 0);
        assertTrue(UpdateService.compareVersions("v1.0.1", "1.0.0") > 0);
        assertEquals(0, UpdateService.compareVersions("v1.2", "1.2.0"));
        assertEquals(0, UpdateService.compareVersions("1.0.1", "1.0.1"));
        assertTrue(UpdateService.compareVersions("1.10.0", "1.9.9") > 0);
        assertTrue(UpdateService.compareVersions("2.0.0", "1.99.99") > 0);
        assertTrue(UpdateService.compareVersions("1.0.0", "1.0.1") < 0);
        assertTrue(UpdateService.compareVersions("1.0.1-beta.1", "1.0.1") == 0);
        assertTrue(UpdateService.isNewer("1.0.1", "1.0.0"));
        assertFalse(UpdateService.isNewer("1.0.0", "1.0.1"));
        assertFalse(UpdateService.isNewer("1.0.1", "1.0.1"));
    }

    @Test
    void redirectFallbackParsing() throws Exception {
        assertEquals("v1.0.2", UpdateService.parseRedirectTag("https://github.com/lsjkkll/qiyuan-editor/releases/tag/v1.0.2"));
        assertEquals("v1.0.2", UpdateService.parseRedirectTag("https://github.com/lsjkkll/qiyuan-editor/releases/tag/v1.0.2?foo=1"));
        assertEquals("", UpdateService.parseRedirectTag("https://github.com/lsjkkll/qiyuan-editor/releases"));
        assertEquals("", UpdateService.parseRedirectTag(null));
        String json = UpdateService.buildRedirectReleaseJson("v1.0.2");
        ObjectNode r = UpdateService.buildResult(json, "1.0.1", false);
        assertTrue(r.path("hasUpdate").asBoolean());
        assertEquals("1.0.2", r.path("latestVersion").asText());
        assertEquals("https://github.com/lsjkkll/qiyuan-editor/releases/tag/v1.0.2", r.path("htmlUrl").asText());
        assertEquals("https://github.com/lsjkkll/qiyuan-editor/releases/download/v1.0.2/GenesisEditor-Setup-1.0.2.exe", r.path("assets").get(0).path("url").asText());
        assertEquals("GenesisEditor-Portable-1.0.2-win-x64.zip", r.path("assets").get(1).path("name").asText());
        ObjectNode r2 = UpdateService.buildResult(json, "1.0.2", false);
        assertFalse(r2.path("hasUpdate").asBoolean());
    }

    @Test
    void parseLatestReleaseJson() throws Exception {
        String json = "{\"tag_name\":\"v1.0.2\",\"name\":\"起源图文编辑器 v1.0.2\",\"html_url\":\"https://github.com/lsjkkll/qiyuan-editor/releases/tag/v1.0.2\"," +
                "\"published_at\":\"2026-12-20T00:00:00Z\",\"body\":\"修复若干问题\",\"assets\":[" +
                "{\"name\":\"GenesisEditor-Setup-1.0.2.exe\",\"size\":123456,\"browser_download_url\":\"https://github.com/lsjkkll/qiyuan-editor/releases/download/v1.0.2/GenesisEditor-Setup-1.0.2.exe\"}," +
                "{\"name\":\"GenesisEditor-Portable-1.0.2-win-x64.zip\",\"size\":234567,\"browser_download_url\":\"https://github.com/lsjkkll/qiyuan-editor/releases/download/v1.0.2/GenesisEditor-Portable-1.0.2-win-x64.zip\"}]}";
        ObjectNode o = UpdateService.parseLatest(json);
        assertEquals("v1.0.2", o.path("tag").asText());
        assertEquals("1.0.2", o.path("latestVersion").asText());
        assertEquals("https://github.com/lsjkkll/qiyuan-editor/releases/tag/v1.0.2", o.path("htmlUrl").asText());
        assertEquals("修复若干问题", o.path("notes").asText());
        assertEquals(2, o.path("assets").size());
        assertEquals("GenesisEditor-Setup-1.0.2.exe", o.path("assets").get(0).path("name").asText());
        assertEquals(234567, o.path("assets").get(1).path("size").asLong());
        assertThrows(IOException.class, () -> UpdateService.parseLatest("{}"));
        assertThrows(IOException.class, () -> UpdateService.parseLatest("not json"));

        ObjectNode r = UpdateService.buildResult(json, "1.0.1", true);
        assertTrue(r.path("hasUpdate").asBoolean());
        assertEquals("1.0.1", r.path("currentVersion").asText());
        assertFalse(r.path("manual").asBoolean() == false);
        ObjectNode r2 = UpdateService.buildResult(json, "1.0.2", false);
        assertFalse(r2.path("hasUpdate").asBoolean());
        ObjectNode r3 = UpdateService.buildResult("oops", "1.0.2", true);
        assertFalse(r3.path("hasUpdate").asBoolean());
        assertTrue(r3.path("error").asText().length() > 0);
    }
}
