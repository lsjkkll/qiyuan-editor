package cn.genesis.editor;

import cn.genesis.editor.importer.ImportResult;
import cn.genesis.editor.importer.ImportService;
import cn.genesis.editor.model.ArticleDocument;
import cn.genesis.editor.model.AssetStore;
import cn.genesis.editor.model.DocNode;
import cn.genesis.editor.model.TextRun;
import cn.genesis.editor.storage.ProjectIO;
import cn.genesis.editor.util.ImageUtil;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** 导入器 / 工程文件 的单元测试（使用交接包中的真实样本，只读）。 */
public class ImportServiceTest {

    static Path parentDir() {
        String p = System.getProperty("genesis.test.parentdir", "..");
        return Path.of(p).toAbsolutePath().normalize();
    }

    static Path sample(String name) {
        Path p = parentDir().resolve(name);
        if (!Files.exists(p)) throw new org.opentest4j.TestAbortedException("样本不存在，跳过：" + p);
        return p;
    }

    static List<DocNode> flatten(ArticleDocument doc, String tag) {
        List<DocNode> out = new ArrayList<>();
        for (DocNode ch : doc.chapters) ArticleDocument.walk(ch, n -> { if (tag.equals(n.tag)) out.add(n); });
        return out;
    }

    static void printChapters(String label, ArticleDocument doc) {
        StringBuilder sb = new StringBuilder(label + " chapters=" + doc.chapters.size() + " texts=" + doc.textCount() + " imgs=" + doc.imageCount() + "\n");
        for (int i = 0; i < doc.chapters.size(); i++) {
            DocNode c = doc.chapters.get(i);
            sb.append("  [").append(i + 1).append("] ").append(c.tag).append(" name=").append(c.name).append(" kids=").append(c.kidsOrEmpty().size()).append('\n');
        }
        System.out.println(sb);
    }

    @Test
    void legacyLatestPrototype() throws Exception {
        ImportService svc = new ImportService();
        ImportResult r = svc.importFile(sample("方寸之间_流程合段_起源图文编辑器.html"));
        printChapters("legacy", r.doc);
        assertEquals("legacy", r.report.mode);
        assertEquals(10, r.doc.chapters.size());
        assertEquals(65, r.doc.textCount());
        assertEquals(20, r.doc.imageCount());
        assertEquals(20, r.assets.size());
        assertTrue(r.doc.title.startsWith("方寸之间"));
        assertEquals("题图", r.doc.chapters.get(0).name);
        assertEquals("导语", r.doc.chapters.get(1).name);
        assertEquals("赛事介绍", r.doc.chapters.get(2).name);
        assertEquals("编辑与审核", r.doc.chapters.get(9).name);
        // 合并后的比赛流程为一段 315 字符
        List<DocNode> ps = flatten(r.doc, "p");
        assertTrue(ps.stream().anyMatch(p -> p.text != null && p.text.length() == 315 && p.text.startsWith("本次比赛采用环形赛道")), "315 字符流程段");
        // 表格：11 行成绩 + 表头
        List<DocNode> trs = flatten(r.doc, "tr");
        assertEquals(12, trs.size());
        assertEquals(2, flatten(r.doc, "th").size());
        assertEquals(22, flatten(r.doc, "td").size());
        // 成绩准确性（顺序不变）
        String[][] expected = {
                {"重生之回学校造车队", "24"}, {"跑不好撕赛道队", "26"}, {"小资历队", "27"}, {"噜噜快跑队", "27.6"},
                {"木头人队", "28"}, {"狂笑之蛙", "28"}, {"菜徐坤队", "29.9"}, {"对队", "37.9"}, {"勇敢向上队", "45"},
                {"right组", "62.4"}, {"嗯嗯嗯队", "155"}};
        List<DocNode> tds = flatten(r.doc, "td");
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i][0], tds.get(i * 2).text, "队名 " + i);
            assertEquals(expected[i][1], tds.get(i * 2 + 1).text, "成绩 " + i);
        }
        assertEquals(0, r.report.missingImages.size());
        // 结尾四行 + 分组
        List<DocNode> ch9 = r.doc.chapters.get(9).kids;
        assertEquals(6, ch9.size());
        assertTrue(ch9.get(0).text.contains("文字 | 刘时嘉"));
        // 所有图片资源可解码
        for (var a : r.assets.all()) {
            assertNotNull(ImageUtil.sniffMime(a.data));
            assertTrue(a.meta.width > 0 && a.meta.height > 0, "尺寸探测 " + a.meta.id);
        }
        // 关注我们章节含二维码图片
        int[] qrCount = {0};
        ArticleDocument.walk(r.doc.chapters.get(8), n -> { if (n.isImage()) qrCount[0]++; });
        assertEquals(1, qrCount[0]);
    }

    @Test
    void staticSingleFileWithBase64() throws Exception {
        ImportService svc = new ImportService();
        ImportResult r = svc.importFile(sample("第二版三种格式/01 方寸之间（单文件）.html"));
        printChapters("single", r.doc);
        assertEquals("embedded", r.assets.all().iterator().next().meta.origin);
        assertEquals(20, r.doc.imageCount());
        assertEquals(20, r.assets.size());
        assertEquals(0, r.report.missingImages.size());
        // 第二版静态稿为旧内容：9 个带标题章节 + 题图，20 张图
        assertEquals(9, r.doc.chapters.size());
        assertTrue(r.doc.exportCss.contains("main{"));
    }

    @Test
    void separatedImagesRelative() throws Exception {
        ImportService svc = new ImportService();
        ImportResult r = svc.importFile(sample("方寸之间.html"));
        printChapters("separated", r.doc);
        assertEquals(20, r.doc.imageCount());
        assertEquals(20, r.assets.size());
        assertEquals(0, r.report.missingImages.size());
        assertEquals(9, r.doc.chapters.size());
        assertEquals("题图", r.doc.chapters.get(0).name);
        assertEquals("赛事介绍", r.doc.chapters.get(2).name);
        assertTrue(r.doc.textCount() > 60);
    }

    @Test
    void zipBundleImport() throws Exception {
        ImportService svc = new ImportService();
        ImportResult r = svc.importFile(sample("第二版三种格式/02 图片分离版.zip"));
        printChapters("zip", r.doc);
        assertEquals("zip", r.report.mode);
        assertEquals(20, r.doc.imageCount());
        assertEquals(20, r.assets.size());
        assertEquals(0, r.report.missingImages.size());
    }

    @Test
    void wechatOriginalRemoteImages() throws Exception {
        ImportService svc = new ImportService();
        ImportResult r = svc.importFile(sample("article-wechat-mmbiz.html"));
        printChapters("wechat", r.doc);
        assertEquals("html", r.report.mode);
        assertEquals(18, r.doc.imageCount());
        assertEquals(0, r.assets.size());
        assertEquals(18, r.report.missingImages.size());
        assertTrue(r.report.missingImages.stream().allMatch(m -> "remote".equals(m.get("reason"))));
        // 正文内容完整
        List<DocNode> ps = flatten(r.doc, "p");
        assertTrue(ps.stream().anyMatch(p -> p.text != null && p.text.contains("第十五届双基智能车竞赛")));
        assertTrue(r.doc.chapters.size() >= 5, "chapters=" + r.doc.chapters.size());
    }

    @Test
    void genericComplexHtml() throws Exception {
        Path dir = Files.createTempDirectory("genesis-import-test");
        byte[] png = tinyPng();
        Files.write(dir.resolve("pic.png"), png);
        Files.createDirectories(dir.resolve("sub"));
        Files.write(dir.resolve("sub/b.png"), png);
        String html = """
                <!doctype html><html><head><meta charset="utf-8"><title>通用测试文章</title>
                <style>/* c */ .lead{color:#123456} body{font-family:"Microsoft YaHei"} .box{background:url(https://evil.example/x.png)} @import url(https://evil.example/a.css); </style>
                </head><body style="background:#fafafa">
                <main style="padding:10px">
                  <h1>通用测试文章</h1>
                  <p class="lead" style="font-size:18px;color:#333" onclick="alert(1)">第一段，含 <strong>加粗</strong>、<a href="javascript:alert(1)">坏链接</a> 与 <a href="https://example.com/ok">好链接</a>，还有 <span style="color:#c00;position:fixed">红色文字</span>。</p>
                  <p style="background:url(javascript:alert(1))">第二段<br>换行内容</p>
                  <img src="pic.png" alt="本地图" style="width:100%%">
                  <img src="./sub/b.png" alt="子目录图">
                  <img src="data:image/png;base64,%s" alt="内嵌图">
                  <img src="https://example.com/remote.jpg" alt="远程图">
                  <img src="missing/not-found.jpg" alt="缺失图">
                  <script>alert('xss')</script><iframe src="https://evil.example"></iframe>
                  <h2>表格小节</h2>
                  <table style="width:100%%;border-collapse:collapse"><thead><tr><th>列一</th><th colspan="2">列二</th></tr></thead>
                  <tbody><tr><td>甲</td><td>1</td><td>2</td></tr><tr><td>乙</td><td>3</td><td>4</td></tr></tbody></table>
                  <ul><li>无序列表一</li><li>无序列表二</li></ul>
                  <blockquote>引用文字</blockquote><hr>
                  <div style="display:flex;gap:8px"><div style="flex:1">左栏</div><div style="flex:1">右栏</div></div>
                </main></body></html>
                """.formatted(Base64.getEncoder().encodeToString(png));
        Files.writeString(dir.resolve("article.html"), html, StandardCharsets.UTF_8);
        ImportService svc = new ImportService();
        ImportResult r = svc.importFile(dir.resolve("article.html"));
        printChapters("generic", r.doc);
        assertEquals("通用测试文章", r.doc.title);
        // pic.png、sub/b.png、内嵌图内容相同 → 按哈希去重后共 1 个资源
        assertEquals(1, r.assets.size());
        assertEquals(5, r.doc.imageCount());
        assertEquals(2, r.report.missingImages.size(), "remote + missing-local");
        assertEquals(1, (int) r.report.dropped.getOrDefault("script", 0));
        assertEquals(1, (int) r.report.dropped.getOrDefault("iframe", 0));
        String json = cn.genesis.editor.util.Json.write(r.doc);
        assertFalse(json.contains("javascript:"), "不得保留 javascript: 链接");
        assertFalse(json.contains("position:fixed"), "不得保留 fixed 定位");
        assertFalse(json.contains("alert("), "不得保留事件属性/脚本");
        assertFalse(json.contains("evil.example"), "不得保留外部 url/@import");
        assertTrue(json.contains("https://example.com/ok"), "安全链接保留");
        assertTrue(json.contains("加粗"), "富文本 runs 保留");
        // 富文本 runs：第一段包含加粗与链接
        DocNode first = flatten(r.doc, "p").get(0);
        assertNotNull(first.runs, "第一段应为富文本 runs");
        assertTrue(first.runs.stream().anyMatch(x -> x.text.contains("加粗") && x.style != null && x.style.contains("font-weight:700")));
        assertTrue(first.runs.stream().anyMatch(x -> "https://example.com/ok".equals(x.href)));
        assertTrue(first.runs.stream().anyMatch(x -> x.text.contains("红色文字") && x.style.contains("color:#c00") && !x.style.contains("position")));
        // 表头 colspan
        List<DocNode> ths = flatten(r.doc, "th");
        assertEquals(2, ths.size());
        assertEquals("2", ths.get(1).attr("colspan"));
        // 章节：2 个（h1 + h2）
        assertEquals(2, r.doc.chapters.size());
        assertEquals("通用测试文章", r.doc.chapters.get(0).name);
        assertEquals("表格小节", r.doc.chapters.get(1).name);
        // CSS 保留有效 class 规则且去除危险内容
        assertTrue(r.doc.exportCss.contains(".lead{color:#123456"));
        assertFalse(r.doc.exportCss.contains("@import"));
        assertFalse(r.doc.exportCss.contains("evil.example"));
        // 作用域化
        String scoped = cn.genesis.editor.util.CssSanitizer.scope(r.doc.exportCss);
        assertTrue(scoped.contains("#paper .lead{"));
        assertTrue(scoped.contains("#paper main{"));
        assertFalse(scoped.contains("#paper body{"));
    }

    @Test
    void zipSlipSafety() throws Exception {
        Path zipPath = Files.createTempDirectory("genesis-zip-test").resolve("evil.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath))) {
            zos.putNextEntry(new ZipEntry("clean.html"));
            zos.write("<html><body><p>安全内容</p><img src=\"../../etc/passwd\"></body></html>".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("../../escape.txt"));
            zos.write("evil".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        ImportService svc = new ImportService();
        ImportResult r = svc.importFile(zipPath);
        assertEquals(1, r.report.missingImages.size(), "越界路径图片不会读取到内容");
        assertTrue(r.report.warnings.stream().anyMatch(w -> w.contains("不安全的 ZIP 路径")));
        assertTrue(cn.genesis.editor.util.Json.write(r.doc).contains("安全内容"));
    }

    @Test
    void projectRoundTrip() throws Exception {
        ImportService svc = new ImportService();
        ImportResult r = svc.importFile(sample("方寸之间_流程合段_起源图文编辑器.html"));
        Path dir = Files.createTempDirectory("genesis-proj-test");
        Path file = dir.resolve("方寸之间.geditor");
        ProjectIO io = new ProjectIO();
        String before = cn.genesis.editor.util.Json.write(r.doc);
        byte[] thumb = ProjectIO.makeThumbnail(r.doc, r.assets);
        assertNotNull(thumb);
        io.save(file, r.doc, r.assets, "<!doctype html><html><body><main>snapshot</main></body></html>", thumb, null, null);
        assertTrue(Files.size(file) > 1_000_000);
        ProjectIO.LoadedProject lp = io.load(file);
        assertEquals(r.doc.title, lp.doc.title);
        assertEquals(before, cn.genesis.editor.util.Json.write(lp.doc), "document.json 往返一致");
        assertEquals(20, lp.assets.size());
        assertEquals("geditor", lp.manifest.format);
        assertEquals(ProjectManifestVersion(), lp.manifest.formatVersion);
        // 原文件不受影响
        String after = cn.genesis.editor.util.Json.write(r.doc);
        assertEquals(before, after);
    }

    static int ProjectManifestVersion() { return cn.genesis.editor.model.ProjectManifest.FORMAT_VERSION; }

    @Test
    void debugTree() throws Exception {
        ImportResult r = new ImportService().importFile(sample("方寸之间.html"));
        for (int i = 0; i < r.doc.chapters.size(); i++) {
            DocNode c = r.doc.chapters.get(i);
            System.out.println("CH" + i + " name=" + c.name + " style=" + c.style);
            dump(c, 1);
        }
    }

    static void dump(DocNode n, int d) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < d; i++) sb.append("  ");
        sb.append(n.tag).append(" id=").append(n.id);
        if (n.text != null) sb.append(" TEXT(").append(n.text.length()).append(")=").append(n.text.substring(0, Math.min(22, n.text.length())));
        if (n.runs != null) sb.append(" RUNS(").append(n.runs.size()).append(")=").append(n.runs.get(0).text.substring(0, Math.min(16, n.runs.get(0).text.length())));
        if (n.pic != null) sb.append(" PIC=").append(n.pic);
        if (n.missing != null) sb.append(" MISSING");
        if (n.remoteSrc != null) sb.append(" REMOTE");
        sb.append(" st=").append(n.style == null ? "" : n.style.substring(0, Math.min(60, n.style.length())));
        System.out.println(sb);
        if (n.kids != null) for (DocNode k : n.kids) dump(k, d + 1);
    }

    static byte[] tinyPng() throws Exception {
        java.awt.image.BufferedImage bi = new java.awt.image.BufferedImage(4, 3, java.awt.image.BufferedImage.TYPE_INT_RGB);
        bi.setRGB(0, 0, 0xFF3366);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(bi, "png", bo);
        return bo.toByteArray();
    }
}
