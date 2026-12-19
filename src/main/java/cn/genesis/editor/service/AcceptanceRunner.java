package cn.genesis.editor.service;

import cn.genesis.editor.GenesisApp;
import cn.genesis.editor.util.ImageUtil;
import cn.genesis.editor.util.Json;
import cn.genesis.editor.util.Log;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import javafx.embed.swing.SwingFXUtils;
import javafx.scene.image.WritableImage;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 打包后 EXE / 开发运行的自检入口（--selftest 输出目录）。
 * 在真实窗口中驱动编辑器完成验收流程并输出 JSON 报告与截图。
 * 通过环境变量 GENESIS_SELFTEST_STAGE 选择阶段（默认 p0）。
 */
public final class AcceptanceRunner {
    private final GenesisApp app;
    private final Path outDir;
    private final ObjectNode report = Json.obj();
    private final ArrayNode steps = Json.arr();
    private int failCount = 0;

    public AcceptanceRunner(GenesisApp app, Path outDir) {
        this.app = app;
        this.outDir = outDir;
    }

    private void log(String msg) { Log.info("[selftest] " + msg); }

    private String env(String key) { return System.getenv(key); }

    private boolean step(String name, boolean ok) { return step(name, ok, null); }

    private boolean step(String name, boolean ok, String detail) {
        ObjectNode s = Json.obj();
        s.put("name", name);
        s.put("ok", ok);
        if (detail != null) s.put("detail", detail);
        steps.add(s);
        if (!ok) failCount++;
        log((ok ? "PASS " : "FAIL ") + name + (detail != null ? " — " + detail : ""));
        return ok;
    }

    private boolean check(String name, boolean cond) { return step(name, cond, null); }
    private boolean check(String name, boolean cond, String detail) { return step(name, cond, detail); }

    public void shot(String name) {
        try {
            // 先把窗口提到前台并等待一小段时间，确保被其它窗口遮挡时 WebView 仍在持续绘制最新帧
            GenesisApp.fx(() -> { app.stage.setIconified(false); app.stage.toFront(); app.stage.requestFocus(); return null; });
            Thread.sleep(260);
            WritableImage wi = GenesisApp.fx(() -> app.stage.getScene().snapshot(null));
            if (wi == null) return;
            BufferedImage bi = SwingFXUtils.fromFXImage(wi, null);
            if (bi == null) return;
            Path f = outDir.resolve(name.endsWith(".png") ? name : name + ".png");
            ImageIO.write(bi, "png", f.toFile());
        } catch (Throwable e) { log("截图失败 " + name + ": " + e.getMessage()); }
    }

    public boolean waitJs(String expr, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            String r = app.js("(function(){try{return (" + expr + ")?'1':'0';}catch(e){return '0';}})()");
            if ("1".equals(r)) return true;
            Thread.sleep(100);
        }
        return false;
    }

    /** 执行 JS 表达式并返回其 JSON 字符串（结果为 Java String 时返回 JSON 引号字符串）。 */
    public String eval(String jsExpr) { return app.js("JSON.stringify(" + jsExpr + ")"); }

    public JsonNode evalTree(String jsExpr) {
        String s = eval(jsExpr);
        JsonNode n = s == null ? null : Json.treeOrNull(s);
        return n;
    }

    private static String sha256(Path f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(Files.readAllBytes(f));
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private Path samples() {
        String s = env("GENESIS_SAMPLES");
        if (s != null && !s.isBlank()) return Path.of(s);
        return Path.of("").toAbsolutePath().getParent();
    }

    private Path work() throws Exception {
        Path w = outDir.resolve("work");
        Files.createDirectories(w);
        return w;
    }

    private void closeAllModals() {
        app.js("(function(){var n=0;while(G.util.isModalOpen()&&n++<8)G.util.closeTopModal();})()");
    }

    private void clickModalPrimary() {
        app.js("(function(){var b=document.querySelector('#modalRoot .modal-foot .btn.primary');if(b)b.click();})()");
    }

    private void clickModalButton(String text) {
        app.js("(function(){var bs=document.querySelectorAll('#modalRoot .modal-foot .btn');for(var i=0;i<bs.length;i++){if(bs[i].textContent.indexOf(" + GenesisApp.jsStr(text) + ")>=0){bs[i].click();return;}}})()");
    }

    private String activeId() { return app.js("(function(){var d=G.App.active();return d?d.id:'';})()"); }

    /** 直接关闭当前文档（不经过未保存确认对话框），并清理宿主会话。 */
    private void forceCloseActive() {
        closeAllModals();
        String id = activeId();
        if (id == null || id.isBlank()) return;
        app.js("window.__genesisAPI.closeDoc(" + GenesisApp.jsStr(id) + ")");
        GenesisApp.projects.closedDoc(id);
        try { Thread.sleep(250); } catch (InterruptedException ignored) { }
    }

    /** 打开文件并等待导入报告弹窗出现；返回是否成功。 */
    private boolean openHtmlExpectModal(Path p) throws Exception {
        closeAllModals();
        GenesisApp.projects.openPathSync(p.toAbsolutePath().toString(), false);
        boolean opened = waitJs("G.util.isModalOpen()", 20000);
        Thread.sleep(350);
        return opened;
    }

    private boolean openProjectWait(Path p) throws Exception {
        closeAllModals();
        GenesisApp.projects.openPathSync(p.toAbsolutePath().toString(), false);
        String pathJs = GenesisApp.jsStr(p.toAbsolutePath().toString());
        return waitJs("G.App.active() && G.App.active().meta && G.App.active().meta.filePath === " + pathJs + " && !G.util.isModalOpen()", 20000);
    }

    private static String makeDataUrl(int w, int h, String format, Color c1, Color c2, String label) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        java.awt.GradientPaint gp = new java.awt.GradientPaint(0, 0, c1, w, h, c2);
        g.setPaint(gp);
        g.fillRect(0, 0, w, h);
        g.setColor(new Color(255, 255, 255, 220));
        g.setFont(new Font("Microsoft YaHei", Font.BOLD, Math.max(16, w / 18)));
        g.drawString(label, 24, h / 2);
        g.dispose();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        if ("png".equalsIgnoreCase(format)) ImageIO.write(img, "png", bo);
        else {
            javax.imageio.ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
            javax.imageio.ImageWriteParam p = writer.getDefaultWriteParam();
            p.setCompressionMode(javax.imageio.ImageWriteParam.MODE_EXPLICIT);
            p.setCompressionQuality(0.9f);
            try (javax.imageio.stream.ImageOutputStream ios = ImageIO.createImageOutputStream(bo)) {
                writer.setOutput(ios);
                writer.write(null, new javax.imageio.IIOImage(img, null, null), p);
            }
            writer.dispose();
        }
        String mime = "png".equalsIgnoreCase(format) ? "image/png" : "image/jpeg";
        return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bo.toByteArray());
    }

    // ============================================================
    // P0 验收：导入 / 编辑保存 / 导出
    // ============================================================
    private void stageP0() throws Exception {
        Path work = work();
        Path samples = samples();
        Path prototype = samples.resolve("方寸之间_流程合段_起源图文编辑器.html");
        String protoHashBefore = sha256(prototype);

        // ---------- 测试 1：导入最新原型 ----------
        boolean opened = openHtmlExpectModal(prototype);
        check("导入最新原型文件并弹出导入报告", opened);
        shot("p0-01-import-report");
        JsonNode st = evalTree("(function(){var d=G.App.active();if(!d)return null;return {title:d.title,chapters:d.chapters.length,photos:d.photos.length,missing:d.photos.filter(function(p){return G.Render.isMissingImg(d,p);}).length,sourceType:d.meta.sourceType};})()");
        report.set("importState", st);
        check("原型文件识别为旧版起源图文文件（seed 数据）", st != null && "legacy".equals(st.path("sourceType").asText("")), st == null ? "null" : st.toString());
        check("章节数 = 10", st != null && st.path("chapters").asInt() == 10);
        check("图片数 = 20 且无缺失", st != null && st.path("photos").asInt() == 20 && st.path("missing").asInt() == 0);

        clickModalPrimary();
        Thread.sleep(1200);
        shot("p0-02-editor");

        JsonNode dom = evalTree("(function(){var d=G.App.active();var imgs=Array.from(document.querySelectorAll('#paper img'));var loaded=imgs.filter(function(i){return i.complete&&i.naturalWidth>0;}).length;var miss=document.querySelectorAll('#paper .imgMissing').length;var outline=document.querySelectorAll('#outline .out-item').length;var trs=Array.from(document.querySelectorAll('#paper tbody tr'));var teams=trs.map(function(tr){return tr.children[0].textContent.trim();});var times=trs.map(function(tr){return tr.children[1].textContent.trim();});var p315=null;d.nodes.forEach(function(n){if(G.isText(n)){var t=G.Runs.plain(G.Runs.runsOf(n));if(t.indexOf('本次比赛采用环形赛道')===0)p315={len:t.length};}});var chNames=d.chapters.map(function(c){return c.name||'';});var ch8=0;G.Model.walk(d.chapters[8],function(n){if(G.isImage(n))ch8++;});var ch9=(d.chapters[9].kids||[]).length;var ch9first='';G.Model.walk(d.chapters[9],function(n){if(G.isText(n)&&!ch9first)ch9first=G.Runs.plain(G.Runs.runsOf(n));});return {loaded:loaded,missing:miss,outline:outline,teams:teams,times:times,p315:p315,chNames:chNames,ch8imgs:ch8,ch9kids:ch9,ch9first:ch9first};})()");
        report.set("prototypeDom", dom);
        check("20 张图片全部成功显示（DOM 加载完成）", dom != null && dom.path("loaded").asInt() == 20 && dom.path("missing").asInt() == 0, dom == null ? "null" : "loaded=" + dom.path("loaded").asInt() + " missing=" + dom.path("missing").asInt());
        check("左侧目录 10 个章节", dom != null && dom.path("outline").asInt() == 10);
        String[][] expected = {{"重生之回学校造车队", "24"}, {"跑不好撕赛道队", "26"}, {"小资历队", "27"}, {"噜噜快跑队", "27.6"}, {"木头人队", "28"}, {"狂笑之蛙", "28"}, {"菜徐坤队", "29.9"}, {"对队", "37.9"}, {"勇敢向上队", "45"}, {"right组", "62.4"}, {"嗯嗯嗯队", "155"}};
        boolean teamsOk = dom != null && dom.path("teams").size() == 11;
        if (teamsOk) for (int i = 0; i < expected.length; i++) {
            if (!expected[i][0].equals(dom.path("teams").get(i).asText()) || !expected[i][1].equals(dom.path("times").get(i).asText())) { teamsOk = false; break; }
        }
        check("11 支队伍成绩准确且顺序不变（DOM 表格）", teamsOk, dom == null ? "" : dom.path("teams").toString() + " / " + dom.path("times").toString());
        check("合并后的比赛流程段落保持 315 字", dom != null && dom.path("p315").isObject() && dom.path("p315").path("len").asInt() == 315);
        check("二维码图片位于「关注我们」章节", dom != null && dom.path("ch8imgs").asInt() == 1 && dom.path("chNames").get(8).asText().contains("关注"));
        check("结尾 4 行与编辑审核署名完整", dom != null && dom.path("ch9kids").asInt() == 6 && dom.path("ch9first").asText().contains("文字 | 刘时嘉"));

        // 视图与宽度检查
        app.js("G.App.setPaperWidth(320)"); Thread.sleep(450);
        JsonNode w320 = evalTree("({w:Math.round(document.querySelector('#paper').getBoundingClientRect().width),ws:document.getElementById('widthS').textContent})");
        check("宽度切换到 320px 生效", w320 != null && w320.path("w").asInt() <= 320 && "320".equals(w320.path("ws").asText()));
        shot("p0-03-width320");
        app.js("G.App.setPaperWidth(390)"); Thread.sleep(300);
        app.js("G.App.setMode('read')"); Thread.sleep(450);
        JsonNode rd = evalTree("({ce:document.querySelectorAll('#paper [contenteditable]').length, bodyRead:document.body.classList.contains('read'), imgs:document.querySelectorAll('#paper img').length})");
        check("纯阅读预览模式无编辑控件", rd != null && rd.path("ce").asInt() == 0 && rd.path("bodyRead").asBoolean() && rd.path("imgs").asInt() == 20, String.valueOf(rd));
        shot("p0-04-read");
        app.js("G.App.setMode('edit')"); Thread.sleep(350);
        app.js("G.App.toggleSplit()");
        boolean pvReady = waitJs("G.App.pvReady === true", 8000);
        Thread.sleep(900);
        check("编辑 + 手机预览双栏：预览 iframe 就绪", pvReady);
        shot("p0-05-split");
        app.js("G.App.toggleSplit()"); Thread.sleep(300);
        app.js("G.App.toggleFullPreview()"); Thread.sleep(500);
        JsonNode fp = evalTree("({full:document.body.classList.contains('fullpreview'), read:document.body.classList.contains('read'), ce:document.querySelectorAll('#paper [contenteditable]').length})");
        check("全屏预览模式", fp != null && fp.path("full").asBoolean() && fp.path("read").asBoolean() && fp.path("ce").asInt() == 0);
        shot("p0-06-fullpreview");
        app.js("G.App.toggleFullPreview()"); Thread.sleep(500);

        // ---------- 测试 2：其他 HTML 导入 ----------
        ArrayNode imports = Json.arr();
        Object[][] cases = {
                {"方寸之间.html", 9, 20, 0},
                {"第二版三种格式/01 方寸之间（单文件）.html", 9, 20, 0},
                {"第二版三种格式/02 方寸之间（图片分离）.html", 9, 20, 0},
                {"第二版三种格式/02 图片分离版.zip", 9, 20, 0},
                {"article-wechat-mmbiz.html", 9, 18, 18}
        };
        for (Object[] c : cases) {
            Path f = samples.resolve((String) c[0]);
            if (!Files.exists(f)) { step("导入 " + c[0] + "（文件不存在，跳过）", false); continue; }
            forceCloseActive();
            boolean ok = openHtmlExpectModal(f);
            JsonNode s2 = evalTree("(function(){var d=G.App.active();if(!d)return null;return {chapters:d.chapters.length,photos:d.photos.length,missing:d.photos.filter(function(p){return G.Render.isMissingImg(d,p);}).length,assets:Object.keys(d.assets||{}).length,sourceType:d.meta.sourceType};})()");
            ObjectNode rec = Json.obj();
            rec.put("file", (String) c[0]);
            rec.set("state", s2);
            imports.add(rec);
            boolean good = ok && s2 != null && s2.path("chapters").asInt() == (int) c[1] && s2.path("photos").asInt() == (int) c[2] && s2.path("missing").asInt() == (int) c[3];
            check("导入 " + c[0] + "（章节 " + c[1] + " / 图片 " + c[2] + " / 缺失 " + c[3] + "）", good, String.valueOf(s2));
            if (((String) c[0]).contains("article-wechat")) {
                clickModalPrimary(); Thread.sleep(900);
                JsonNode w = evalTree("({ph:document.querySelectorAll('#paper .imgMissing').length, imgs:document.querySelectorAll('#paper img').length})");
                check("微信原文：18 张网络图片以占位框显示", w != null && w.path("ph").asInt() == 18 && w.path("imgs").asInt() == 0, String.valueOf(w));
                shot("p0-07-wechat-placeholders");
            }
        }
        report.set("imports", imports);
        forceCloseActive();
        app.js("G.App.setPaperWidth(390)");

        // ---------- 测试 3：编辑并保存 ----------
        boolean reOpened = openHtmlExpectModal(prototype);
        check("重新打开原型文件准备编辑", reOpened);
        clickModalPrimary(); Thread.sleep(900);
        String docId = activeId();

        // (a) 修改中文段落：在导语段落开头插入文字
        String r1 = app.js("(function(){var d=G.App.active();var n=null;d.nodes.forEach(function(x){if(G.isText(x)&&x.tag==='p'&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('11 支队伍、24 名同学')>=0&&!n)n=x;});if(!n)return 'NO_NODE';G.Edit.focusLeaf(d,n,0,0);var ok=document.execCommand('insertText',false,'【验收】');return ok?'OK':'FAIL';})()");
        Thread.sleep(200);
        JsonNode afterEdit = evalTree("(function(){var d=G.App.active();var n=null;d.nodes.forEach(function(x){if(G.isText(x)&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('11 支队伍、24 名同学')>=0&&!n)n=x;});return n?{text:G.Runs.plain(G.Runs.runsOf(n)),dirty:d.dirty}:null;})()");
        check("修改中文段落（在光标处输入文字）", "OK".equals(r1) && afterEdit != null && afterEdit.path("text").asText().startsWith("【验收】") && afterEdit.path("dirty").asBoolean(), String.valueOf(r1) + " / " + (afterEdit == null ? "" : afterEdit.path("text").asText().substring(0, 20)));

        // 撤销 / 重做
        app.js("G.Model.undo(G.App.active())"); Thread.sleep(250);
        String afterUndo = app.js("(function(){var d=G.App.active();var t='';d.nodes.forEach(function(x){if(G.isText(x)&&t===''&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('11 支队伍、24 名同学')>=0)t=G.Runs.plain(G.Runs.runsOf(x));});return t;})()");
        check("撤销：文字修改被还原", afterUndo != null && !afterUndo.startsWith("【验收】"));
        app.js("G.Model.redo(G.App.active())"); Thread.sleep(250);
        String afterRedo = app.js("(function(){var d=G.App.active();var t='';d.nodes.forEach(function(x){if(G.isText(x)&&t===''&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('11 支队伍、24 名同学')>=0)t=G.Runs.plain(G.Runs.runsOf(x));});return t;})()");
        check("重做：文字修改恢复", afterRedo != null && afterRedo.startsWith("【验收】"));

        // (b) 局部加粗
        String r2 = app.js("(function(){var d=G.App.active();var n=null;d.nodes.forEach(function(x){if(G.isText(x)&&x.tag==='p'&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('11 支队伍、24 名同学')>=0&&!n)n=x;});if(!n)return 'NO_NODE';var t=G.Runs.plain(G.Runs.runsOf(n));var a=t.indexOf('11 支队伍、24 名同学');G.Edit.focusLeaf(d,n,a,a+'11 支队伍、24 名同学'.length);G.Cmd.run('bold');return 'OK';})()");
        Thread.sleep(250);
        JsonNode bold = evalTree("(function(){var d=G.App.active();var n=null;d.nodes.forEach(function(x){if(G.isText(x)&&x.tag==='p'&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('11 支队伍、24 名同学')>=0&&!n)n=x;});var runs=G.Runs.runsOf(n);return {plain:G.Runs.plain(runs),runs:runs.map(function(r){return {t:r.text.slice(0,24),s:r.style||''};})};})()");
        boolean boldOk = false;
        if (bold != null && bold.has("runs")) {
            String plain = bold.path("plain").asText();
            boldOk = plain.startsWith("【验收】") && !plain.startsWith("【验收】11 支队伍");
            for (JsonNode rn : bold.path("runs")) {
                if ("11 支队伍、24 名同学".equals(rn.path("t").asText()) && rn.path("s").asText().contains("font-weight:700")) boldOk = true;
            }
            // 确保加粗没有波及整段
            if (plain.length() > 40) {
                JsonNode runs = bold.path("runs");
                int boldChars = 0;
                for (JsonNode rn : runs) if (rn.path("s").asText().contains("font-weight:700")) boldChars += rn.path("t").asText().length();
                if (boldChars != "11 支队伍、24 名同学".length()) boldOk = false;
            }
        }
        check("局部加粗：只加粗选中的「11 支队伍、24 名同学」", "OK".equals(r2) && boldOk, bold == null ? "null" : bold.toString());

        // (c) 插入图片（DataURL → 资产 → 插入正文）
        String dataUrlPng = makeDataUrl(320, 200, "png", new Color(24, 91, 212), new Color(142, 227, 208), "验收测试图 A");
        JsonNode meta1 = Json.treeOrNull(app.js("window.__host.addAssetFromDataUrl(" + GenesisApp.jsStr(docId) + "," + GenesisApp.jsStr(dataUrlPng) + ",'验收测试图A.png')"));
        boolean ins1 = false;
        if (meta1 != null && meta1.has("id")) {
            app.js("(function(){var d=G.App.active();var m=" + meta1.toString() + ";G.Images.insertImageNodes(d,[m],null);})()");
            Thread.sleep(400);
            JsonNode ph = evalTree("({photos:G.App.active().photos.length, missing:G.App.active().photos.filter(function(p){return G.Render.isMissingImg(G.App.active(),p);}).length})");
            ins1 = ph != null && ph.path("photos").asInt() == 21 && ph.path("missing").asInt() == 0;
            check("插入图片：图片数 20 → 21 且正常显示", ins1, String.valueOf(ph));
        } else check("插入图片：创建测试图片资产", false, String.valueOf(meta1));

        // (d) 替换图片 + 裁剪 + 压缩
        String dataUrlJpg = makeDataUrl(800, 600, "jpg", new Color(180, 62, 53), new Color(255, 196, 120), "验收替换图 B JPEG");
        JsonNode meta2 = Json.treeOrNull(app.js("window.__host.addAssetFromDataUrl(" + GenesisApp.jsStr(docId) + "," + GenesisApp.jsStr(dataUrlJpg) + ",'验收替换图B.jpg')"));
        boolean rep = false;
        if (meta2 != null && meta2.has("id")) {
            String m1id = meta1.path("id").asText();
            app.js("(function(){var d=G.App.active();var m=" + meta2.toString() + ";var node=null;d.photos.forEach(function(p){if(p.pic===" + GenesisApp.jsStr(m1id) + ")node=p;});if(node)G.Images.replaceImage(d,node,m);})()");
            Thread.sleep(400);
            JsonNode rp = evalTree("(function(){var d=G.App.active();var hit=null;d.photos.forEach(function(p){if(p.pic===" + GenesisApp.jsStr(meta2.path("id").asText()) + ")hit=p;});return {found:!!hit,missing:document.querySelectorAll('#paper .imgMissing').length,photos:d.photos.length};})()");
            rep = rp != null && rp.path("found").asBoolean() && rp.path("missing").asInt() == 0;
            check("替换图片：新图片生效", rep, String.valueOf(rp));
            // 裁剪 + 旋转 90°
            JsonNode crop = Json.treeOrNull(app.js("window.__host.cropAsset(" + GenesisApp.jsStr(docId) + "," + GenesisApp.jsStr(meta2.path("id").asText()) + ",0.1,0.1,0.1,0.1,90,'crop')"));
            boolean cropOk = crop != null && crop.has("id") && crop.path("derivedFrom").asText().equals(meta2.path("id").asText());
            if (cropOk) {
                app.js("(function(){var d=G.App.active();var m=" + crop.toString() + ";G.Images.addAsset(d,m);var node=null;d.photos.forEach(function(p){if(p.pic===" + GenesisApp.jsStr(meta2.path("id").asText()) + ")node=p;});if(!node)return;G.Model.remember(d);node.origPic=node.pic;node.pic=m.id;node.crop=JSON.stringify({l:0.1,t:0.1,r:0.1,b:0.1,rot:90});G.Render.renderAll(d);G.Model.changed(d,'structure');})()");
                Thread.sleep(400);
                JsonNode cp = evalTree("(function(){var d=G.App.active();var hit=null;d.photos.forEach(function(p){if(p.origPic===" + GenesisApp.jsStr(meta2.path("id").asText()) + ")hit=p;});return hit?{pic:hit.pic,orig:hit.origPic,w:document.querySelectorAll('#paper .imgMissing').length}:null;})()");
                cropOk = cp != null && crop.path("id").asText().equals(cp.path("pic").asText()) && meta2.path("id").asText().equals(cp.path("orig").asText()) && cp.path("w").asInt() == 0;
                check("非破坏性裁剪 + 旋转 90°：生成派生资源并保留原图", cropOk, String.valueOf(crop) + " / " + String.valueOf(cp));
            } else check("非破坏性裁剪 + 旋转 90°：生成派生资源并保留原图", false, String.valueOf(crop));
            // 压缩原 JPEG
            JsonNode comp = Json.treeOrNull(app.js("window.__host.compressAsset(" + GenesisApp.jsStr(docId) + "," + GenesisApp.jsStr(meta2.path("id").asText()) + ",0.6)"));
            boolean compOk = comp != null && comp.has("id") && comp.path("derivedOp").asText().startsWith("compress") && comp.path("size").asLong() < meta2.path("size").asLong();
            check("压缩图片：生成更小的派生资源并保留原图引用", compOk, comp == null ? "null" : ("size " + meta2.path("size").asLong() + " → " + comp.path("size").asLong()));
        } else check("替换图片：创建测试图片资产", false, String.valueOf(meta2));

        // (e) 再插入一张并删除（验证删除与撤销栈）
        String dataUrlPng2 = makeDataUrl(240, 160, "png", new Color(26, 127, 90), new Color(180, 230, 120), "验收测试图 C");
        JsonNode meta3 = Json.treeOrNull(app.js("window.__host.addAssetFromDataUrl(" + GenesisApp.jsStr(docId) + "," + GenesisApp.jsStr(dataUrlPng2) + ",'验收测试图C.png')"));
        if (meta3 != null && meta3.has("id")) {
            app.js("(function(){var d=G.App.active();var m=" + meta3.toString() + ";G.Images.insertImageNodes(d,[m],null);var target=null;d.photos.forEach(function(p){if(p.pic===m.id)target=p;});if(target){d.selected=target.id;G.Cmd.run('removeNode');}})()");
            Thread.sleep(400);
            JsonNode dl = evalTree("({photos:G.App.active().photos.length,qr:G.App.active().photos.filter(function(p){return p.alt&&p.alt.indexOf('二维码')>=0;}).length})");
            check("删除图片：图片数回到 21（可撤销），二维码未受影响", dl != null && dl.path("photos").asInt() == 21 && dl.path("qr").asInt() >= 1, String.valueOf(dl));
            String undoDel = app.js("(function(){G.Model.undo(G.App.active());var c=G.App.active().photos.length;G.Model.redo(G.App.active());return String(c);})()");
            check("删除图片可撤销 / 重做", "22".equals(undoDel), "undo photos=" + undoDel);
            Thread.sleep(300);
        } else check("删除图片：创建测试图片资产", false, String.valueOf(meta3));

        // (f) 图片换位
        String swapRes = app.js("(function(){var d=G.App.active();var a=d.photos[0],b=d.photos[2];var pa=a.pic,pb=b.pic;G.Images.swapPics(d,a.id,b.id);var ok=(a.pic===pb&&b.pic===pa);G.Images.swapPics(d,a.id,b.id);return ok?'OK':'FAIL';})()");
        Thread.sleep(350);
        check("图片换位（拖动/换位命令）", "OK".equals(swapRes), String.valueOf(swapRes));

        // (g) 修改表格：修改单元格文字、新增行、撤销/重做
        String r3 = app.js("(function(){var d=G.App.active();var cell=null;d.nodes.forEach(function(x){if(x.tag==='td'&&G.Runs.plain(G.Runs.runsOf(x))==='嗯嗯嗯队')cell=x;});if(!cell)return 'NO_CELL';G.Edit.focusLeaf(d,cell,0,0);document.execCommand('insertText',false,'【复核】');return 'OK';})()");
        Thread.sleep(300);
        String cellAfter = app.js("(function(){var d=G.App.active();var t='';d.nodes.forEach(function(x){if(x.tag==='td'&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('嗯嗯嗯队')>=0)t=G.Runs.plain(G.Runs.runsOf(x));});return t;})()");
        check("修改表格单元格文字", "OK".equals(r3) && "【复核】嗯嗯嗯队".equals(cellAfter), String.valueOf(cellAfter));
        String r4 = app.js("(function(){var d=G.App.active();var cell=null;d.nodes.forEach(function(x){if(x.tag==='td'&&G.Runs.plain(G.Runs.runsOf(x))==='155')cell=x;});if(!cell)return 'NO_CELL';G.Tables.command(d,'tableAddRowBelow',cell.id);return 'OK';})()");
        Thread.sleep(400);
        int rowsAfterAdd = Integer.parseInt(String.valueOf(eval("document.querySelectorAll('#paper tbody tr').length")));
        check("表格新增行：11 → 12 行", "OK".equals(r4) && rowsAfterAdd == 12, "rows=" + rowsAfterAdd);
        app.js("G.Model.undo(G.App.active())"); Thread.sleep(350);
        int rowsAfterUndo = Integer.parseInt(String.valueOf(eval("document.querySelectorAll('#paper tbody tr').length")));
        check("表格操作可撤销：12 → 11 行", rowsAfterUndo == 11, "rows=" + rowsAfterUndo);
        app.js("G.Model.redo(G.App.active())"); Thread.sleep(350);
        int rowsAfterRedo = Integer.parseInt(String.valueOf(eval("document.querySelectorAll('#paper tbody tr').length")));
        check("表格操作可重做：11 → 12 行", rowsAfterRedo == 12, "rows=" + rowsAfterRedo);
        // 给新行填字
        String r5 = app.js("(function(){var d=G.App.active();var last=null;document.querySelectorAll('#paper tbody tr').forEach(function(tr){last=tr;});var c0=last.children[0].dataset.key,c1=last.children[1].dataset.key;if(!c0)return 'NO_KEY';var n0=d.nodes.get(c0),n1=d.nodes.get(c1);G.Edit.focusLeaf(d,n0,0,0);document.execCommand('insertText',false,'新增队伍');G.Edit.focusLeaf(d,n1,0,0);document.execCommand('insertText',false,'99.9');return 'OK';})()");
        Thread.sleep(300);
        String newRow = app.js("(function(){var last=null;document.querySelectorAll('#paper tbody tr').forEach(function(tr){last=tr;});return last.children[0].textContent.trim()+'|'+last.children[1].textContent.trim();})()");
        check("新行输入文字（新增队伍 / 99.9）", "OK".equals(r5) && "新增队伍|99.9".equals(newRow), String.valueOf(newRow));

        // (h) 保存工程
        Path proj = work.resolve("方寸之间_验收.geditor");
        Files.deleteIfExists(proj);
        GenesisApp.projects.setFilePathForTest(docId, proj.toString());
        app.js("G.App.saveActive(false)");
        boolean saved = false;
        for (int i = 0; i < 300; i++) {
            if (Files.exists(proj) && "1".equals(app.js("(function(){var d=G.App.active();return (d&&!d.dirty&&d.saveStatus==='saved')?'1':'0';})()"))) { saved = true; break; }
            Thread.sleep(150);
        }
        check("保存工程 .geditor（含全部图片）", saved, proj.toString() + (Files.exists(proj) ? " (" + Files.size(proj) + " bytes)" : ""));
        String modelBefore = app.js("G.Model.serialize(G.App.active())");
        Files.writeString(work.resolve("model-before.json"), modelBefore, StandardCharsets.UTF_8);
        // 工程 zip 内容
        try (ZipFile zip = new ZipFile(proj.toFile())) {
            List<String> names = new ArrayList<>();
            var en = zip.entries();
            while (en.hasMoreElements()) { ZipEntry e = en.nextElement(); names.add(e.getName()); }
            boolean hasCore = names.contains("manifest.json") && names.contains("document.json") && names.contains("article.html") && names.contains("styles/article.css") && names.contains("preview/thumbnail.png");
            long assetCount = names.stream().filter(n -> n.startsWith("assets/")).count();
            check("工程包结构：manifest.json / document.json / article.html / assets / styles/article.css / preview/thumbnail.png", hasCore && assetCount >= 20, "assets=" + assetCount);
            JsonNode mf = Json.tree(new String(zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes(), StandardCharsets.UTF_8));
            check("manifest：format=geditor，单一权威源 document.json", "geditor".equals(mf.path("format").asText()) && "document.json".equals(mf.path("authoritative").asText()) && mf.path("formatVersion").asInt() == 1);
            JsonNode dj = Json.tree(new String(zip.getInputStream(zip.getEntry("document.json")).readAllBytes(), StandardCharsets.UTF_8));
            JsonNode beforeTree = Json.tree(modelBefore);
            check("document.json 与保存时的文档模型一致", dj.equals(beforeTree));
        }
        check("原始原型文件未被修改（SHA-256 不变）", protoHashBefore.equals(sha256(prototype)));

        // 关闭并重新打开工程，比较
        forceCloseActive();
        boolean reopened = openProjectWait(proj);
        check("关闭后重新打开工程文件", reopened);
        Thread.sleep(1500);
        JsonNode reopenedState = evalTree("(function(){var d=G.App.active();if(!d)return null;var imgs=Array.from(document.querySelectorAll('#paper img'));return {chapters:d.chapters.length,photos:d.photos.length,missing:d.photos.filter(function(p){return G.Render.isMissingImg(d,p);}).length,loaded:imgs.filter(function(i){return i.complete&&i.naturalWidth>0;}).length,dirty:d.dirty};})()");
        check("重开后：10 章 / 21 图 / 全部加载 / 无缺失 / 未修改状态", reopenedState != null && reopenedState.path("chapters").asInt() == 10 && reopenedState.path("photos").asInt() == 21 && reopenedState.path("loaded").asInt() == 21 && reopenedState.path("missing").asInt() == 0 && !reopenedState.path("dirty").asBoolean(), String.valueOf(reopenedState));
        String modelAfter = app.js("G.Model.serialize(G.App.active())");
        check("重开后的文档模型与保存前完全一致", Json.tree(modelBefore).equals(Json.tree(modelAfter)));
        String textAfter = app.js("(function(){var d=G.App.active();var t='';d.nodes.forEach(function(x){if(G.isText(x)&&t===''&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('11 支队伍、24 名同学')>=0)t=G.Runs.plain(G.Runs.runsOf(x));});return t;})()");
        check("重开后文字修改与局部加粗保留", textAfter != null && textAfter.startsWith("【验收】") && modelAfter.contains("font-weight:700"));
        shot("p0-08-reopened");

        // ---------- 测试 4：导出 ----------
        String docId2 = activeId();
        String html = app.js("G.Render.writeArticle(G.App.active())");
        String plain = app.js("G.Render.plainText(G.App.active())");
        JsonNode dmeta = evalTree("(function(){var d=G.App.active();return {title:d.title,css:d.exportCss||''};})()");
        String title = dmeta.path("title").asText();
        String css = dmeta.path("css").asText();
        ObjectNode exOpts = Json.obj("fileName", "方寸之间_验收导出", "quality", 0.92, "maxSide", 0, "imgWidth", 750, "scale", 2, "pdfScale", 1.5, "css", css);

        Path singleOut = outDir.resolve("方寸之间_验收导出.html");
        String rSingle = GenesisApp.exports.coreSingleHtml(docId2, html, title, Json.write(exOpts), singleOut);
        JsonNode rs = Json.treeOrNull(rSingle);
        check("导出单文件 HTML", rs != null && rs.path("ok").asBoolean(false) && Files.size(singleOut) > 100_000, rSingle);
        String singleText = Files.readString(singleOut, StandardCharsets.UTF_8);
        check("单文件 HTML：离线自包含（data: 图片、无 genesis 协议、无脚本）", singleText.contains("data:image/") && !singleText.contains("genesis://") && !singleText.toLowerCase().contains("<script") && singleText.contains("本次比赛采用环形赛道") && singleText.contains("刘时嘉") && singleText.contains("【验收】"));

        String rFolder = GenesisApp.exports.coreHtmlFolder(docId2, html, title, css, Json.write(exOpts), outDir);
        JsonNode rf = Json.treeOrNull(rFolder);
        Path folderIndex = rf != null && rf.path("ok").asBoolean(false) ? Path.of(rf.path("path").asText()) : null;
        boolean folderOk = folderIndex != null && Files.exists(folderIndex);
        long folderImgs = 0;
        if (folderOk) {
            try (var s = Files.list(folderIndex.getParent().resolve("images"))) { folderImgs = s.count(); }
        }
        check("导出 HTML + 素材文件夹（images/ + styles/article.css）", folderOk && folderImgs == 21 && Files.exists(folderIndex.getParent().resolve("styles/article.css")) && Files.readString(folderIndex, StandardCharsets.UTF_8).contains("images/"), "images=" + folderImgs + " path=" + folderIndex);

        String rKit = GenesisApp.exports.corePasteKit(docId2, html, title, plain, outDir);
        JsonNode rk = Json.treeOrNull(rKit);
        Path kitDir = rk != null && rk.path("ok").asBoolean(false) ? Path.of(rk.path("path").asText()) : null;
        boolean kitOk = isValidKit(kitDir);
        check("导出公众号粘贴版（正文 + 编号图片 + 清单 + zip）", kitOk, rKit);
        if (kitOk) {
            String pasteText = Files.readString(kitDir.resolve("粘贴用正文.html"), StandardCharsets.UTF_8);
            check("粘贴用正文：图片位置替换为【图片NN】标记、无 img 标签", pasteText.contains("【图片01") && !pasteText.contains("<img") && pasteText.contains("本次比赛采用环形赛道"));
        }

        // 长图 PNG / JPG / PDF
        Path pngOut = outDir.resolve("方寸之间_长图.png");
        String rPng = GenesisApp.exports.exportLongImageTo(docId2, Json.write(Json.obj("format", "png", "imgWidth", 750, "scale", 2, "quality", 0.92, "css", css)), pngOut);
        boolean pngOk = Files.exists(pngOut) && rPng != null && rPng.contains("\"ok\":true");
        String pngDim = "";
        if (pngOk) {
            BufferedImage im = ImageIO.read(pngOut.toFile());
            pngDim = im == null ? "decode-fail" : im.getWidth() + "x" + im.getHeight();
            pngOk = im != null && im.getWidth() == 1500 && im.getHeight() > 2000;
        }
        check("导出高清长图 PNG（750×2 倍宽度 = 1500px）", pngOk, pngDim + " / " + rPng + " / " + (Files.exists(pngOut) ? Files.size(pngOut) + " bytes" : ""));

        Path jpgOut = outDir.resolve("方寸之间_长图.jpg");
        String rJpg = GenesisApp.exports.exportLongImageTo(docId2, Json.write(Json.obj("format", "jpg", "imgWidth", 750, "scale", 2, "quality", 0.9, "css", css)), jpgOut);
        boolean jpgOk = Files.exists(jpgOut) && rJpg != null && rJpg.contains("\"ok\":true");
        String jpgDim = "";
        if (jpgOk) {
            BufferedImage im = ImageIO.read(jpgOut.toFile());
            jpgDim = im == null ? "decode-fail" : im.getWidth() + "x" + im.getHeight();
            jpgOk = im != null && im.getWidth() == 1500;
        }
        check("导出高清长图 JPG", jpgOk, jpgDim + " / " + (Files.exists(jpgOut) ? Files.size(jpgOut) + " bytes" : ""));

        Path pdfOut = outDir.resolve("方寸之间_验收.pdf");
        String rPdf = GenesisApp.exports.exportPdfTo(docId2, Json.write(Json.obj("imgWidth", 750, "pdfScale", 1.5, "css", css)), pdfOut);
        boolean pdfOk = Files.exists(pdfOut) && rPdf != null && rPdf.contains("\"ok\":true");
        int pages = 0;
        if (pdfOk) {
            try (var pd = org.apache.pdfbox.pdmodel.PDDocument.load(pdfOut.toFile())) { pages = pd.getNumberOfPages(); }
            pdfOk = pages >= 2;
        }
        check("导出 PDF（A4 分页）", pdfOk, "pages=" + pages + " / " + (Files.exists(pdfOut) ? Files.size(pdfOut) + " bytes" : ""));

        // 复制到公众号（富文本剪贴板）
        String rCopy = GenesisApp.exports.copyWechat(docId2, html, plain);
        JsonNode rc = Json.treeOrNull(rCopy);
        check("复制到公众号：富文本 + 纯文本写入剪贴板", rc != null && rc.path("ok").asBoolean(false) && rc.path("images").asInt() == 21 && rc.path("missing").asInt() == 0, rCopy);
        report.put("clipboardTextHead", String.valueOf(GenesisApp.clipboard.clipboardText()).substring(0, Math.min(40, String.valueOf(GenesisApp.clipboard.clipboardText()).length())));

        // 导出边界
        ObjectNode exp = Json.obj();
        exp.put("singleHtml", singleOut.toAbsolutePath().toString());
        exp.put("folderIndex", folderIndex == null ? "" : folderIndex.toAbsolutePath().toString());
        exp.put("kitDir", kitDir == null ? "" : kitDir.toAbsolutePath().toString());
        exp.put("longPng", pngOut.toAbsolutePath().toString());
        exp.put("longJpg", jpgOut.toAbsolutePath().toString());
        exp.put("pdf", pdfOut.toAbsolutePath().toString());
        report.set("exports", exp);
    }

    private static boolean isValidKit(Path kitDir) {
        if (kitDir == null || !Files.isDirectory(kitDir)) return false;
        try {
            if (!Files.exists(kitDir.resolve("粘贴用正文.html")) || !Files.exists(kitDir.resolve("预览（含图片）.html")) || !Files.exists(kitDir.resolve("粘贴清单.txt"))) return false;
            long imgs;
            try (var s = Files.list(kitDir.resolve("图片"))) { imgs = s.count(); }
            Path zip = kitDir.getParent().resolve(kitDir.getFileName().toString() + ".zip");
            return imgs == 21 && Files.exists(zip) && Files.size(zip) > 100_000;
        } catch (Exception e) { return false; }
    }

    // ============================================================
    // 后续阶段占位（在后续迭代中实现）
    // ============================================================
    private void stageReopen() throws Exception {
        Path proj = Path.of(env("GENESIS_SELFTEST_PROJECT"));
        boolean ok = openProjectWait(proj);
        step("新进程启动后打开工程文件", ok);
        Thread.sleep(1500);
        String modelAfter = app.js("G.Model.serialize(G.App.active())");
        Path beforeFile = Path.of(env("GENESIS_SELFTEST_BEFORE"));
        if (Files.exists(beforeFile)) {
            String before = Files.readString(beforeFile, StandardCharsets.UTF_8);
            check("新进程重开后文档模型与保存前一致", Json.tree(before).equals(Json.tree(modelAfter)));
        }
        shot("reopen");
    }

    // ============================================================
    // P1 验收：模板 / 图片组合排版 / 素材库 / 表格 / 多文档标签
    // ============================================================
    private void stageP1() throws Exception {
        Path work = work();
        Path samples = samples();
        // ---------- 内置「起源」模板新建 ----------
        String rTpl = app.js("(function(){G.Templates.applyTemplate(G.Templates.builtinAll()[0],'new');return 'OK';})()");
        boolean okNew = waitJs("G.App.active() && G.App.active().chapters.length===10", 6000);
        Thread.sleep(1800);
        shot("p1-01-template-genesis");
        JsonNode tj = evalTree("(function(){var d=G.App.active();var imgs=Array.from(document.querySelectorAll('#paper img'));return {title:d.title,chapters:d.chapters.length,photos:d.photos.length,missing:d.photos.filter(function(p){return G.Render.isMissingImg(d,p);}).length,loaded:imgs.filter(function(i){return i.complete&&i.naturalWidth>0;}).length};})()");
        check("内置「起源」模板新建文章：10 章节 / 2 张占位图正常显示", "OK".equals(rTpl) && okNew && tj != null && tj.path("chapters").asInt() == 10 && tj.path("photos").asInt() == 2 && tj.path("missing").asInt() == 0 && tj.path("loaded").asInt() == 2, String.valueOf(tj));
        String tplText = app.js("G.Render.plainText(G.App.active())");
        check("起源模板含赛道元素 / 比赛成绩表 / 关注 / 编辑审核模块", tplText != null && tplText.contains("赛道元素") && tplText.contains("比赛成绩") && tplText.contains("扫码关注") && tplText.contains("审核"));
        JsonNode coverMeta = evalTree("(function(){var d=G.App.active();return G.Model.assetMeta(d,d.photos[0].pic);})()");
        check("起源模板题图为 4:5 比例（750×938）", coverMeta != null && coverMeta.path("width").asInt() == 750 && coverMeta.path("height").asInt() == 938, coverMeta == null ? "null" : coverMeta.path("width").asInt() + "x" + coverMeta.path("height").asInt());
        JsonNode bodyP = evalTree("(function(){var d=G.App.active();var r=null;d.nodes.forEach(function(n){if(!r&&G.isText(n)&&n.tag==='p'&&/16px/.test(n.style||'')&&/1\\.8/.test(n.style||'')&&/text-indent:2em/.test(n.style||''))r={fs:16};});return r;})()");
        check("起源模板正文：16px / 1.8 行高 / 首行缩进两字", bodyP != null);

        // ---------- 自定义模板 ----------
        String rSaveTpl = app.js("(function(){var d=G.App.active();return window.__host.templateSave(JSON.stringify({docId:d.id,name:'我的起源模板',desc:'验收用自定义模板',doc:{title:'我的模板文章',exportCss:d.exportCss,bodyStyle:d.bodyStyle,chapters:d.chapters}}));})()");
        JsonNode stj = Json.treeOrNull(rSaveTpl);
        String customId = stj != null && stj.path("ok").asBoolean(false) ? stj.path("id").asText() : "";
        check("保存当前文章为自定义模板（自动内嵌图片）", stj != null && stj.path("ok").asBoolean(false) && !customId.isBlank(), String.valueOf(stj));
        String listTpl = app.js("window.__host.templateList()");
        check("模板列表包含自定义模板", listTpl != null && listTpl.contains("我的起源模板"));
        app.js("G.Templates.open()");
        Thread.sleep(800);
        shot("p1-02-templates-dialog");
        check("模板管理界面列出内置与自定义模板并显示预览", "1".equals(app.js("(function(){return (document.querySelectorAll('#modalRoot .tpl-item').length>=2&&document.querySelector('#modalRoot .tpl-preview-paper img'))?'1':'0';})()")));
        app.js("G.util.closeTopModal()");
        Thread.sleep(250);
        String customJson = app.js("window.__host.templateGet(" + GenesisApp.jsStr(customId) + ")");
        Path gtpl = work.resolve("我的起源模板.gtpl");
        Files.writeString(gtpl, customJson == null ? "" : customJson, StandardCharsets.UTF_8);
        JsonNode imp = Json.treeOrNull(GenesisApp.templates.importFromFile(gtpl));
        check("模板导出为 .gtpl 文件并重新导入", imp != null && imp.path("ok").asBoolean(false), String.valueOf(imp));
        if (imp != null && imp.path("ok").asBoolean(false)) GenesisApp.templates.delete(imp.path("id").asText());
        String rUseCustom = app.js("(function(){var t=JSON.parse(window.__host.templateGet(" + GenesisApp.jsStr(customId) + "));G.Templates.applyTemplate(t,'new');return 'OK';})()");
        waitJs("G.App.active() && G.App.active().title==='我的模板文章'", 5000);
        Thread.sleep(1500);
        JsonNode uj = evalTree("(function(){var d=G.App.active();var imgs=Array.from(document.querySelectorAll('#paper img'));return {title:d.title,chapters:d.chapters.length,photos:d.photos.length,missing:d.photos.filter(function(p){return G.Render.isMissingImg(d,p);}).length,loaded:imgs.filter(function(i){return i.complete&&i.naturalWidth>0;}).length};})()");
        check("用自定义模板新建文章（图片随模板复用，无缺失）", "OK".equals(rUseCustom) && uj != null && uj.path("title").asText().equals("我的模板文章") && uj.path("chapters").asInt() == 10 && uj.path("photos").asInt() == 2 && uj.path("missing").asInt() == 0 && uj.path("loaded").asInt() == 2, String.valueOf(uj));
        check("删除自定义模板", "true".equals(GenesisApp.templates.delete(customId)));
        forceCloseActive();
        forceCloseActive();

        // ---------- 图片组合排版 ----------
        ArrayNode layoutsReport = Json.arr();
        List<String> urls = new ArrayList<>();
        int[][] rgb = {{24, 91, 212}, {180, 62, 53}, {26, 127, 90}, {154, 70, 160}, {200, 130, 20}, {20, 140, 160}, {90, 90, 200}, {200, 80, 120}, {70, 150, 60}};
        for (int i = 0; i < 9; i++) urls.add(makeDataUrl(360, 240, "png", new Color(rgb[i][0], rgb[i][1], rgb[i][2]), new Color(230, 238, 250), "布局测试图 " + (i + 1)));
        String urlsJson = Json.write(urls);
        String[] kinds = {"two", "three", "grid4", "grid9", "lr", "rl"};
        for (String kind : kinds) {
            app.js("G.Templates.applyTemplate(G.Templates.builtinAll()[0],'new')");
            waitJs("G.App.active() && G.App.active().chapters.length===10", 5000);
            Thread.sleep(250);
            String script = "(function(){var d=G.App.active();var urls=" + urlsJson + ";var metas=[];for(var i=0;i<urls.length;i++){metas.push(JSON.parse(window.__host.addAssetFromDataUrl(d.id,urls[i],'验收布局'+i+'.png')));}" +
                    "G.Images.insertImageNodes(d,metas,null);var test=d.photos.filter(function(p){return p.alt&&p.alt.indexOf('验收布局')>=0;});var need={two:2,three:3,grid4:4,grid9:9,lr:1,rl:1}[" + GenesisApp.jsStr(kind) + "];" +
                    "var target=test.slice(0,need);G.Layouts.apply(d," + GenesisApp.jsStr(kind) + ",target);var info=G.Layouts.layoutOf(d,target[0]);var txt=G.Render.plainText(d);" +
                    "return JSON.stringify({photos:d.photos.length,flex:!!info,cells:info?info.cells.length:0,missing:d.photos.filter(function(p){return G.Render.isMissingImg(d,p);}).length,hasText:txt.indexOf('在此输入文字')>=0,rowStyle:info?info.row.style:''});})()";
            String r = app.js(script);
            Thread.sleep(700);
            JsonNode lr = Json.treeOrNull(r);
            int expCells = (kind.equals("two") || kind.equals("lr") || kind.equals("rl")) ? 2 : (kind.equals("three") ? 3 : (kind.equals("grid4") ? 4 : 9));
            boolean good = lr != null && lr.path("photos").asInt() == 11 && lr.path("flex").asBoolean() && lr.path("cells").asInt() == expCells && lr.path("missing").asInt() == 0;
            if (kind.equals("lr") || kind.equals("rl")) good = good && lr.path("hasText").asBoolean();
            ObjectNode rec = Json.obj();
            rec.put("kind", kind);
            rec.set("result", lr);
            layoutsReport.add(rec);
            check("图片组合排版「" + kind + "」生成 flex 布局（" + expCells + " 个单元）", good, r == null ? "null" : r.substring(0, Math.min(220, r.length())));
            if (kind.equals("two")) {
                String adj = app.js("(function(){var d=G.App.active();var p=d.photos.filter(function(x){return x.alt&&x.alt.indexOf('验收布局')>=0;})[0];G.Layouts.adjust(d,p,{gap:12,align:'center',ratios:[2,1]});var info=G.Layouts.layoutOf(d,p);return JSON.stringify({style:info?info.row.style:'',cells:info?info.cells.map(function(c){return c.style||'';}):[]});})()");
                JsonNode aj = Json.treeOrNull(adj);
                String cs0 = aj != null && aj.path("cells").size() > 0 ? aj.path("cells").get(0).asText() : "";
                String cs1 = aj != null && aj.path("cells").size() > 1 ? aj.path("cells").get(1).asText() : "";
                check("组合排版调整：间距 12px / 垂直居中 / 2:1 比例", aj != null && aj.path("style").asText().contains("align-items:center") && cs0.contains("padding:0 6px") && cs0.contains("flex:2 1 0%") && cs1.contains("flex:1 1 0%"), String.valueOf(aj));
            }
            if (kind.equals("grid4") || kind.equals("lr")) {
                app.js("(function(){var d=G.App.active();var t=d.photos.filter(function(x){return x.alt&&x.alt.indexOf('验收布局')>=0;});G.reveal(t[0].id,true);if(t[0])G.Edit.choose(d,t[0].id);})()");
                Thread.sleep(500);
                shot("p1-03-layout-" + kind);
            }
            forceCloseActive();
        }
        report.set("layouts", layoutsReport);

        // ---------- 素材库 ----------
        app.js("G.Templates.applyTemplate(G.Templates.builtinAll()[0],'new')");
        waitJs("G.App.active() && G.App.active().chapters.length===10", 5000);
        Thread.sleep(1300);
        JsonNode libImg = Json.treeOrNull(app.js("(function(){var d=G.App.active();return window.__host.libraryAddImage(d.id,d.photos[1].pic,'验收素材图','图片');})()"));
        String libImgId = libImg != null && libImg.path("ok").asBoolean(false) ? libImg.path("id").asText() : "";
        check("素材库：收藏图片", libImg != null && libImg.path("ok").asBoolean(false) && !libImgId.isBlank(), String.valueOf(libImg));
        byte[] libBytes = GenesisApp.library.imageBytes(libImgId);
        check("素材库：图片文件可读取", libBytes != null && libBytes.length > 100, libBytes == null ? "null" : libBytes.length + " bytes");
        String libList = GenesisApp.library.list();
        check("素材库：列表包含收藏项", libList != null && libList.contains("验收素材图"));
        app.js("(function(){var d=G.App.active();G.Panels.refreshLibrary();G.Panels.insertLibraryItem(d," + GenesisApp.jsStr(libImgId) + ");})()");
        Thread.sleep(1000);
        JsonNode libIns = evalTree("(function(){var d=G.App.active();return {photos:d.photos.length,missing:d.photos.filter(function(p){return G.Render.isMissingImg(d,p);}).length};})()");
        check("素材库：一键插入图片到正文", libIns != null && libIns.path("photos").asInt() == 3 && libIns.path("missing").asInt() == 0, String.valueOf(libIns));
        JsonNode libHtml = Json.treeOrNull(app.js("window.__host.libraryAddHtml('验收文字素材','<p style=\"color:#c00;text-indent:0;\">这是素材库里的文字</p>','文字')"));
        String libHtmlId = libHtml != null && libHtml.path("ok").asBoolean(false) ? libHtml.path("id").asText() : "";
        check("素材库：添加 HTML 片段", !libHtmlId.isBlank(), String.valueOf(libHtml));
        app.js("(function(){var d=G.App.active();G.Panels.refreshLibrary();G.Panels.insertLibraryItem(d," + GenesisApp.jsStr(libHtmlId) + ");})()");
        Thread.sleep(800);
        String hasLibText = app.js("(function(){return G.Render.plainText(G.App.active()).indexOf('这是素材库里的文字')>=0?'1':'0';})()");
        check("素材库：一键插入文字模块", "1".equals(hasLibText));
        app.js("G.Panels.showLeftTab('library')");
        Thread.sleep(600);
        shot("p1-04-library-panel");
        app.js("G.Panels.showLeftTab('outline')");
        String gl = app.js("window.__host.libraryGet(" + GenesisApp.jsStr(libHtmlId) + ")");
        check("素材库：读取素材详情", gl != null && gl.contains("这是素材库里的文字"));
        String rm1 = app.js("window.__host.libraryRemove(" + GenesisApp.jsStr(libImgId) + ")");
        String rm2 = app.js("window.__host.libraryRemove(" + GenesisApp.jsStr(libHtmlId) + ")");
        check("素材库：移除素材", "true".equals(rm1) && "true".equals(rm2) && !GenesisApp.library.list().contains("验收素材图"));

        // ---------- 表格：TSV 粘贴 / 合并 / 拆分 / 增列 ----------
        String tsv = "相机\t负责赛道识别\n电磁\t负责循迹\nIMU\t姿态感知";
        String rTsv = app.js("(function(){var d=G.App.active();var cell=null;d.nodes.forEach(function(x){if(x.tag==='td'&&G.Runs.plain(G.Runs.runsOf(x))==='摄像头')cell=x;});if(!cell)return 'NO_CELL';G.Tables.pasteTSV(d,cell," + GenesisApp.jsStr(tsv) + ");var rows=[];var t=G.Tables.tableOf(d,cell);t.kids.forEach(function(sec){sec.kids.forEach(function(tr){rows.push(tr.kids.map(function(td){return G.Runs.plain(G.Runs.runsOf(td));}).join('|'));});});return JSON.stringify({rows:rows});})()");
        Thread.sleep(450);
        JsonNode tsvj = Json.treeOrNull(rTsv);
        check("表格：粘贴 Excel 风格 TSV 数据（扩展行并填字）", tsvj != null && tsvj.path("rows").size() == 4 && tsvj.path("rows").get(1).asText().equals("相机|负责赛道识别") && tsvj.path("rows").get(2).asText().equals("电磁|负责循迹") && tsvj.path("rows").get(3).asText().equals("IMU|姿态感知"), rTsv);
        String rMerge = app.js("(function(){var d=G.App.active();var cell=null;d.nodes.forEach(function(x){if(x.tag==='td'&&G.Runs.plain(G.Runs.runsOf(x))==='相机')cell=x;});if(!cell)return 'NO';d.selected=cell.id;G.Tables.command(d,'tableMergeRight');var c2=d.nodes.get(cell.id);return JSON.stringify({colspan:c2&&c2.attrs?c2.attrs.colspan:0});})()");
        Thread.sleep(350);
        JsonNode mj = Json.treeOrNull(rMerge);
        check("表格：合并右侧单元格（colspan=2）", mj != null && String.valueOf(mj.path("colspan").asText()).equals("2"), rMerge);
        String rSplit = app.js("(function(){var d=G.App.active();var cell=null;d.nodes.forEach(function(x){if(x.attrs&&String(x.attrs.colspan)==='2')cell=x;});if(!cell)return 'NO';d.selected=cell.id;G.Tables.command(d,'tableSplitCell');return 'OK';})()");
        Thread.sleep(350);
        String anySpan = app.js("(function(){var f='0';G.App.active().nodes.forEach(function(x){if(x.attrs&&x.attrs.colspan&&String(x.attrs.colspan)!=='1')f='1';});return f;})()");
        check("表格：拆分单元格", "OK".equals(rSplit) && "0".equals(anySpan), rSplit + "/" + anySpan);
        String rCol = app.js("(function(){var d=G.App.active();var cell=null;d.nodes.forEach(function(x){if(x.tag==='td'&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('相机')===0&&!cell)cell=x;});if(!cell)return 'NO';d.selected=cell.id;var t=G.Tables.tableOf(d,cell);var before=G.Tables.maxCols(t);G.Tables.command(d,'tableAddColRight');var after=G.Tables.maxCols(G.Tables.tableOf(d,cell));return before+'->'+after;})()");
        check("表格：右侧插入一列", "2->3".equals(rCol), String.valueOf(rCol));
        shot("p1-05-table-tsv");
        forceCloseActive();

        // ---------- 表格排序（原型成绩表） ----------
        Path prototype = samples.resolve("方寸之间_流程合段_起源图文编辑器.html");
        openHtmlExpectModal(prototype);
        clickModalPrimary();
        Thread.sleep(900);
        String origTeams = app.js("JSON.stringify(Array.from(document.querySelectorAll('#paper tbody tr')).map(function(tr){return tr.children[0].textContent.trim();}))");
        String rSort = app.js("(function(){var d=G.App.active();var cell=null;d.nodes.forEach(function(x){if(x.tag==='td'&&G.Runs.plain(G.Runs.runsOf(x))==='重生之回学校造车队')cell=x;});if(!cell)return 'NO';d.selected=cell.id;G.Tables.command(d,'tableSort',{col:1,dir:'desc'});return 'OK';})()");
        Thread.sleep(450);
        String descTeams = app.js("JSON.stringify(Array.from(document.querySelectorAll('#paper tbody tr')).map(function(tr){return tr.children[0].textContent.trim()+'|'+tr.children[1].textContent.trim();}))");
        JsonNode dt = Json.treeOrNull(descTeams);
        check("表格：按用时列降序排序（整行随动）", "OK".equals(rSort) && dt != null && dt.size() == 11 && dt.get(0).asText().equals("嗯嗯嗯队|155") && dt.get(10).asText().equals("重生之回学校造车队|24"), String.valueOf(descTeams));
        String rSortAsc = app.js("(function(){var d=G.App.active();var cell=null;d.nodes.forEach(function(x){if(x.tag==='td'&&G.Runs.plain(G.Runs.runsOf(x))==='重生之回学校造车队')cell=x;});if(!cell)return 'NO';d.selected=cell.id;G.Tables.command(d,'tableSort',{col:1,dir:'asc'});return 'OK';})()");
        Thread.sleep(450);
        String ascTeams = app.js("JSON.stringify(Array.from(document.querySelectorAll('#paper tbody tr')).map(function(tr){return tr.children[0].textContent.trim()+'|'+tr.children[1].textContent.trim();}))");
        JsonNode at = Json.treeOrNull(ascTeams);
        boolean ascOk = at != null && at.size() == 11;
        double prevT = -1;
        if (ascOk) for (JsonNode row : at) { String[] p2 = row.asText().split("\\|"); double t = Double.parseDouble(p2[1]); if (t < prevT) ascOk = false; prevT = t; }
        check("表格：升序排序按数值排列（24 → 155）", "OK".equals(rSortAsc) && ascOk && at.get(0).asText().equals("重生之回学校造车队|24") && at.get(10).asText().equals("嗯嗯嗯队|155"), String.valueOf(ascTeams));
        app.js("G.Model.undo(G.App.active());G.Model.undo(G.App.active());");
        Thread.sleep(500);
        String undoTeams = app.js("JSON.stringify(Array.from(document.querySelectorAll('#paper tbody tr')).map(function(tr){return tr.children[0].textContent.trim();}))");
        check("表格排序可撤销（两次撤销恢复原始顺序）", origTeams != null && origTeams.equals(undoTeams), String.valueOf(undoTeams));

        // CSV 解析
        Path csv = work.resolve("成绩导入.csv");
        Files.writeString(csv, "\uFEFF\"队伍\",\"说明\",\"用时\"\r\n\"甲队\",\"含,逗号\",\"25.3\"\r\n乙队,\"多行\r\n说明\",\"28\"\r\n", StandardCharsets.UTF_8);
        JsonNode csvRes = Json.treeOrNull(TableFileService.readFile(csv));
        String csvCell = csvRes == null ? "" : csvRes.path("rows").get(2).path(1).asText();
        check("表格：CSV 解析（引号、字段内逗号与换行）", csvRes != null && csvRes.path("ok").asBoolean(false) && csvRes.path("rows").size() == 3 && csvRes.path("rows").get(1).path(1).asText().equals("含,逗号") && csvCell.contains("多行") && csvCell.contains("说明"), csvRes == null ? "null" : csvRes.toString().substring(0, Math.min(220, csvRes.toString().length())));
        // XLSX 解析
        Path xlsx = work.resolve("成绩导入.xlsx");
        writeMiniXlsx(xlsx);
        JsonNode xlRes = Json.treeOrNull(TableFileService.readFile(xlsx));
        check("表格：XLSX（Excel 工作簿）解析", xlRes != null && xlRes.path("ok").asBoolean(false) && xlRes.path("rows").size() == 3 && xlRes.path("rows").get(1).path(0).asText().equals("重生之回学校造车队") && xlRes.path("rows").get(1).path(1).asText().equals("24") && xlRes.path("rows").get(2).path(0).asText().equals("测试队") && xlRes.path("rows").get(2).path(1).asText().equals("27.5"), xlRes == null ? "null" : xlRes.toString());

        // ---------- 多文档标签 ----------
        app.js("G.App.newBlankDoc()");
        Thread.sleep(300);
        app.js("G.App.newBlankDoc()");
        Thread.sleep(400);
        JsonNode tabs = evalTree("({count:document.querySelectorAll('#tabs .tab').length,active:document.querySelectorAll('#tabs .tab.active').length,docs:G.App.docs.length})");
        check("多文档标签：同时打开 3 篇文章并显示 3 个标签", tabs != null && tabs.path("count").asInt() == 3 && tabs.path("docs").asInt() == 3 && tabs.path("active").asInt() == 1, String.valueOf(tabs));
        String firstId = app.js("G.App.docs[0].id");
        app.js("G.App.activateDoc(" + GenesisApp.jsStr(firstId) + ")");
        Thread.sleep(500);
        String sw = app.js("(function(){var d=G.App.active();return d.id+'|'+(d.photos?d.photos.length:0)+'|'+(document.querySelector('#tabs .tab.active .tab-title').textContent);})()");
        check("多文档标签：点击切换回第一篇（原型文章）", sw != null && sw.startsWith(firstId + "|20|"), String.valueOf(sw));
        shot("p1-06-multitab");
        forceCloseActive();
        forceCloseActive();
        Thread.sleep(400);
        check("关闭多余标签后剩余第一篇", "1".equals(app.js("String(G.App.docs.length)")));
        forceCloseActive();
    }

    /** 生成一个最小可用的 XLSX 文件用于解析测试。 */
    private static void writeMiniXlsx(Path file) throws Exception {
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(Files.newOutputStream(file))) {
            putZip(zos, "[Content_Types].xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"xml\" ContentType=\"application/xml\"/></Types>");
            putZip(zos, "xl/workbook.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets><sheet name=\"成绩\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>");
            putZip(zos, "xl/_rels/workbook.xml.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/></Relationships>");
            putZip(zos, "xl/sharedStrings.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><sst xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" count=\"3\" uniqueCount=\"3\"><si><t>队伍</t></si><si><t>用时</t></si><si><t>重生之回学校造车队</t></si></sst>");
            putZip(zos, "xl/worksheets/sheet1.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData>" +
                    "<row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\" t=\"s\"><v>1</v></c></row>" +
                    "<row r=\"2\"><c r=\"A2\" t=\"s\"><v>2</v></c><c r=\"B2\"><v>24</v></c></row>" +
                    "<row r=\"3\"><c r=\"A3\" t=\"inlineStr\"><is><t>测试队</t></is></c><c r=\"B3\"><v>27.5</v></c></row>" +
                    "</sheetData></worksheet>");
        }
    }

    private static void putZip(java.util.zip.ZipOutputStream zos, String name, String content) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    // ============================================================
    // P2 验收：发布前检查 / 查找替换 / 源代码模式 / AI 辅助 / 历史版本
    // ============================================================
    private void stageP2() throws Exception {
        Path samples = samples();
        Path prototype = samples.resolve("方寸之间_流程合段_起源图文编辑器.html");

        // ---------- 发布前检查（空白文章构造问题） ----------
        app.js("G.App.newBlankDoc()");
        Thread.sleep(500);
        app.js("(function(){var d=G.App.active();var ch=d.chapters[0];var mk=function(){return G.Model.newNodeId(d,'n');};" +
                "ch.kids=[{id:mk(),tag:'p',style:'margin:0 0 18px;font-size:10px;color:#1d1d1f;',orig:'margin:0 0 18px;font-size:10px;color:#1d1d1f;',text:'在此输入文字，，这是测试。。'}," +
                "{id:mk(),tag:'p',style:'margin:0 0 18px;font-size:16px;',text:''}," +
                "{id:mk(),tag:'p',style:'margin:0 0 18px;font-size:16px;',text:'第一行'+String.fromCharCode(10,10,10)+'第二行  '}," +
                "{id:mk(),style:'width:100%;',missing:true,missingName:'丢失.jpg',alt:'丢失'}];G.Render.renderAll(d);G.Model.changed(d,'structure');})()");
        Thread.sleep(500);
        shot("p2-01-check-before");
        JsonNode before = evalTree("(function(){var r={};G.Check.analyze(G.App.active()).forEach(function(i){r[i.rule]=(r[i.rule]||0)+1;});return r;})()");
        boolean beforeOk = before != null && before.path("empty-para").asInt() >= 1 && before.path("line-breaks").asInt() >= 1 && before.path("punctuation").asInt() >= 1 && before.path("font-size").asInt() >= 1 && before.path("missing-image").asInt() >= 1 && before.path("residual-hint").asInt() >= 1 && before.path("meta").asInt() >= 1;
        check("发布前检查：识别空段落/多余换行/标点/字号/缺失图片/残留提示/标题", beforeOk, String.valueOf(before));
        app.js("G.Check.open()");
        Thread.sleep(700);
        shot("p2-02-check-dialog");
        JsonNode dlg = evalTree("({items:document.querySelectorAll('#modalRoot .chk-item').length,chips:document.querySelectorAll('#modalRoot .chk-chip').length,fixBtn:!!Array.from(document.querySelectorAll('#modalRoot .modal-foot .btn')).find(function(b){return b.textContent.indexOf('全部自动修复')>=0;})})");
        check("发布前检查对话框：列出问题项与分类筛选", dlg != null && dlg.path("items").asInt() >= 6 && dlg.path("chips").asInt() >= 4 && dlg.path("fixBtn").asBoolean(), String.valueOf(dlg));
        clickModalButton("全部自动修复");
        Thread.sleep(900);
        JsonNode after = evalTree("(function(){var r={};G.Check.analyze(G.App.active()).forEach(function(i){r[i.rule]=(r[i.rule]||0)+1;});return r;})()");
        boolean fixOk = after != null && !after.has("empty-para") && !after.has("line-breaks") && !after.has("punctuation") && !after.has("font-size") && after.path("missing-image").asInt() == 1 && after.path("residual-hint").asInt() >= 1;
        check("发布前检查：一键自动修复（空段落/换行/标点/字号），缺失图片保留待人工处理", fixOk, String.valueOf(after));
        String fixedText = app.js("G.Render.plainText(G.App.active())");
        check("自动修复结果：标点合并为全角、段内连续换行折叠", fixedText != null && fixedText.contains("在此输入文字，这是测试。") && !fixedText.contains("，，"), fixedText == null ? "null" : fixedText.replace("\n", "\\n"));
        shot("p2-03-check-after");
        closeAllModals();
        app.js("G.Model.undo(G.App.active())");
        Thread.sleep(400);
        JsonNode undone = evalTree("(function(){var r={};G.Check.analyze(G.App.active()).forEach(function(i){r[i.rule]=(r[i.rule]||0)+1;});return r;})()");
        check("自动修复可撤销（Ctrl+Z）", undone != null && undone.path("empty-para").asInt() >= 1 && undone.path("punctuation").asInt() >= 1, String.valueOf(undone));
        forceCloseActive();

        // ---------- 查找替换 ----------
        openHtmlExpectModal(prototype);
        clickModalPrimary();
        Thread.sleep(900);
        String plainBefore = app.js("G.Render.plainText(G.App.active())");
        String hl = app.js("(window.CSS&&CSS.highlights)?'1':'0'");
        report.put("cssHighlightsSupported", "1".equals(hl));
        app.js("G.Find.open(true)");
        Thread.sleep(350);
        JsonNode finfo = Json.treeOrNull(app.js("(function(){var i=document.getElementById('findInput');i.value='车模';i.dispatchEvent(new Event('input',{bubbles:true}));return 'ok';})()"));
        Thread.sleep(500);
        String fcount = app.js("document.getElementById('findCount').textContent");
        shot("p2-04-find");
        check("查找：高亮全部匹配并显示计数", fcount != null && fcount.contains("/") && !fcount.startsWith("0"), "count=" + fcount + " highlights=" + hl);
        app.js("(function(){document.getElementById('replaceInput').value='赛车';document.getElementById('replaceAll').click();})()");
        Thread.sleep(800);
        String plainReplaced = app.js("G.Render.plainText(G.App.active())");
        boolean repOk = plainReplaced != null && plainReplaced.contains("参赛赛车") && !plainReplaced.contains("车模");
        String fcount2 = app.js("document.getElementById('findCount').textContent");
        check("全部替换：所有「车模」替换为「赛车」", repOk, "after count=" + fcount2);
        app.js("G.Model.undo(G.App.active())");
        Thread.sleep(400);
        String plainUndo = app.js("G.Render.plainText(G.App.active())");
        check("全部替换可一步撤销", plainUndo != null && plainUndo.equals(plainBefore), plainUndo == null ? "null" : ("len=" + plainUndo.length() + " vs " + (plainBefore == null ? 0 : plainBefore.length())));
        app.js("G.Find.close()");
        Thread.sleep(250);

        // ---------- HTML 源代码模式 ----------
        app.js("G.Source.open()");
        Thread.sleep(700);
        JsonNode srcInfo = evalTree("({visible:!document.getElementById('sourceView').hidden,len:(document.getElementById('srcArea')||{value:''}).value.length,hasChapter:(document.getElementById('srcArea')||{value:''}).value.indexOf('data-gen-chapter')>=0,hasAsset:(document.getElementById('srcArea')||{value:''}).value.indexOf('genesis://asset/')>=0,hl:document.querySelectorAll('#srcHl .hl-tag').length})");
        check("源代码模式：显示 HTML 源码、章节标记、图片地址与语法高亮", srcInfo != null && srcInfo.path("visible").asBoolean() && srcInfo.path("len").asInt() > 1000 && srcInfo.path("hasChapter").asBoolean() && srcInfo.path("hasAsset").asBoolean() && srcInfo.path("hl").asInt() > 10, String.valueOf(srcInfo));
        shot("p2-05-source-mode");
        app.js("(function(){var ta=document.getElementById('srcArea');ta.value=ta.value.replace('车队主办并承办','车队主办并承办（源代码修改）');ta.dispatchEvent(new Event('input',{bubbles:true}));})()");
        Thread.sleep(500);
        JsonNode prevInfo = evalTree("({prevImgs:document.querySelectorAll('#srcPrev img').length,prevLoaded:Array.from(document.querySelectorAll('#srcPrev img')).filter(function(i){return i.complete&&i.naturalWidth>0;}).length,prevText:(document.getElementById('srcPrev').textContent||'').indexOf('源代码修改')>=0,mainHtml:(document.querySelector('#srcPrev main')||{innerHTML:''}).innerHTML.slice(0,260),srcImg:(document.getElementById('srcArea').value.match(/<img[^>]*>/)||[''])[0].slice(0,260)})");
        check("源代码实时预览同步更新（含图片渲染）", prevInfo != null && prevInfo.path("prevImgs").asInt() == 20 && prevInfo.path("prevLoaded").asInt() == 20 && prevInfo.path("prevText").asBoolean(), String.valueOf(prevInfo));
        app.js("document.getElementById('srcApply').click()");
        Thread.sleep(900);
        String srcApplied = app.js("G.Render.plainText(G.App.active())");
        check("源代码修改经「应用并返回」生效", srcApplied != null && srcApplied.contains("车队主办并承办（源代码修改）"));
        app.js("G.Model.undo(G.App.active())");
        Thread.sleep(400);
        String srcUndo = app.js("G.Render.plainText(G.App.active())");
        check("源代码应用可撤销", srcUndo != null && !srcUndo.contains("（源代码修改）"));
        // 不完整标签
        app.js("G.Source.open()");
        Thread.sleep(600);
        app.js("(function(){var ta=document.getElementById('srcArea');ta.value=ta.value+'<section data-gen-chapter=\"新增\"><p style=\"color:#c00;\">未闭合的测试段落';ta.dispatchEvent(new Event('input',{bubbles:true}));})()");
        Thread.sleep(500);
        String errText = app.js("document.getElementById('srcErrs').textContent");
        check("源代码模式：基础错误提示（未闭合标签）", errText != null && (errText.contains("未闭合") || errText.contains("尚未闭合")), errText);
        app.js("document.getElementById('srcApply').click()");
        Thread.sleep(900);
        String incText = app.js("G.Render.plainText(G.App.active())");
        check("源代码模式：不完整标签不丢失内容（自动补全并应用）", incText != null && incText.contains("未闭合的测试段落") && incText.contains("本次比赛采用环形赛道"));
        app.js("G.Model.undo(G.App.active())");
        Thread.sleep(400);
        // 内容丢失保护
        app.js("G.Source.open()");
        Thread.sleep(600);
        app.js("(function(){var ta=document.getElementById('srcArea');ta.value='<script>alert(1)</script>';ta.dispatchEvent(new Event('input',{bubbles:true}));})()");
        Thread.sleep(400);
        app.js("document.getElementById('srcApply').click()");
        Thread.sleep(700);
        JsonNode guard = evalTree("({stillOpen:!document.getElementById('sourceView').hidden,textOk:G.Render.plainText(G.App.active()).indexOf('本次比赛采用环形赛道')>=0,noScript:document.querySelectorAll('#paper script').length===0})");
        check("源代码模式：内容异常时拒绝应用，保护原文章", guard != null && guard.path("stillOpen").asBoolean() && guard.path("textOk").asBoolean() && guard.path("noScript").asBoolean(), String.valueOf(guard));
        app.js("document.getElementById('srcCancel').click()");
        Thread.sleep(500);
        String cancelDbg = app.js("(function(){return JSON.stringify({modal:G.util.isModalOpen(),btns:Array.from(document.querySelectorAll('#modalRoot .modal-foot .btn')).map(function(b){return b.textContent;}),dirty:G.Source.isDirty?G.Source.isDirty():'n/a'});})()");
        clickModalButton("放弃修改");
        Thread.sleep(500);
        boolean cancelOk = "1".equals(app.js("document.getElementById('sourceView').hidden?'1':'0'"));
        check("取消源代码模式并放弃修改", cancelOk, cancelOk ? null : cancelDbg);

        // ---------- AI 润色辅助 ----------
        app.js("(function(){var d=G.App.active();window.__aiMd=G.AI.toMarkdown(d);window.__aiPlain=G.AI.toPlain(d);window.__aiPrompt=G.AI.buildPrompt(d);})()");
        JsonNode aiExtract = evalTree("({mdLen:__aiMd.length,hasChapter:__aiMd.indexOf('【章节：导语】')>=0,hasImg:__aiMd.indexOf('[图片：')>=0,plainLen:__aiPlain.length,promptHasRules:__aiPrompt.indexOf('不得改变事实信息')>=0,promptHasMd:__aiPrompt.indexOf('【章节：导语】')>=0})");
        check("AI 辅助：提取原文（Markdown 含章节与图片标记 / 纯文本 / 提示词）", aiExtract != null && aiExtract.path("mdLen").asInt() > 800 && aiExtract.path("hasChapter").asBoolean() && aiExtract.path("hasImg").asBoolean() && aiExtract.path("plainLen").asInt() > 600 && aiExtract.path("promptHasRules").asBoolean() && aiExtract.path("promptHasMd").asBoolean(), String.valueOf(aiExtract));
        app.js("(function(){var m=__aiMd.replace('车队主办并承办','车队主办并承办，现场气氛热烈');m=m.replace('感谢车队赞助商华秋 对 Genesis 起源智能车队的支持。','');m=m.replace('【章节：结语】','AI 新增的一段验收文字。\\n\\n【章节：结语】');window.__aiMod=m;})()");
        app.js("G.AI.open()");
        Thread.sleep(500);
        shot("p2-06-ai-step1");
        app.js("document.querySelector('#modalRoot .ai-steps [data-step=\"2\"]').click()");
        Thread.sleep(350);
        app.js("(function(){var t=document.getElementById('aiInput');t.value=__aiMod;t.dispatchEvent(new Event('input',{bubbles:true}));document.getElementById('aiCompare').click();})()");
        Thread.sleep(700);
        JsonNode aiItems = evalTree("({mod:document.querySelectorAll('#modalRoot .ai-item.modified').length,add:document.querySelectorAll('#modalRoot .ai-item.added').length,del:document.querySelectorAll('#modalRoot .ai-item.deleted').length,same:document.querySelectorAll('#modalRoot .ai-item.same').length,ins:document.querySelectorAll('#modalRoot .ai-diff ins').length})");
        check("AI 辅助：导入修改稿后逐段对比（修改 / 新增 / 疑似删除）", aiItems != null && aiItems.path("mod").asInt() >= 1 && aiItems.path("add").asInt() >= 1 && aiItems.path("del").asInt() >= 1 && aiItems.path("ins").asInt() >= 1, String.valueOf(aiItems));
        shot("p2-07-ai-diff");
        app.js("document.getElementById('aiAcceptAll').click()");
        Thread.sleep(500);
        app.js("(function(){document.querySelectorAll('#modalRoot .ai-item.deleted [data-airej]').forEach(function(b){b.click();});})()");
        Thread.sleep(500);
        app.js("document.getElementById('aiApply').click()");
        Thread.sleep(1000);
        String aiText = app.js("G.Render.plainText(G.App.active())");
        boolean aiOk = aiText != null && aiText.contains("现场气氛热烈") && aiText.contains("AI 新增的一段验收文字。") && aiText.contains("感谢车队赞助商华秋");
        check("AI 辅助：逐段采纳/拒绝后应用（采纳改写与新增，拒绝删除）", aiOk, aiText == null ? "null" : aiText.substring(0, Math.min(240, aiText.length())).replace("\n", " / "));
        app.js("G.Model.undo(G.App.active())");
        Thread.sleep(400);
        String aiUndo = app.js("G.Render.plainText(G.App.active())");
        check("AI 修改可撤销", aiUndo != null && !aiUndo.contains("现场气氛热烈") && !aiUndo.contains("AI 新增的一段验收文字。"));

        // ---------- 历史版本 ----------
        JsonNode dif = evalTree("(function(){var r=G.Diff.diffHtml('第一段'+String.fromCharCode(10)+'第二段'+String.fromCharCode(10)+'第三段','第一段'+String.fromCharCode(10)+'第二段（改）'+String.fromCharCode(10)+'第三段'+String.fromCharCode(10)+'第四段');return {adds:r.adds,dels:r.dels,hasIns:r.html.indexOf('<ins>')>=0,hasDelRow:r.html.indexOf('class=\"dl del\"')>=0,hasInsRow:r.html.indexOf('class=\"dl ins\"')>=0};})()");
        check("版本对比算法（段落级 + 字符级差异）", dif != null && dif.path("adds").asInt() == 2 && dif.path("dels").asInt() == 1 && dif.path("hasIns").asBoolean() && dif.path("hasDelRow").asBoolean() && dif.path("hasInsRow").asBoolean(), String.valueOf(dif));
        JsonNode verA = Json.treeOrNull(app.js("(function(){var d=G.App.active();return window.__host.createVersion(d.id,G.Model.serialize(d),'manual','验收版本A');})()"));
        check("创建手动历史版本", verA != null && verA.has("id") && verA.has("timeText"), String.valueOf(verA));
        String diffText = app.js("(function(){var d=G.App.active();var n=null;d.nodes.forEach(function(x){if(G.isText(x)&&x.tag==='p'&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('11 支队伍、24 名同学')>=0&&!n)n=x;});G.Edit.focusLeaf(d,n,0,0);document.execCommand('insertText',false,'【版本对比】');return 'OK';})()");
        Thread.sleep(300);
        app.js("G.Versions.open()");
        Thread.sleep(600);
        shot("p2-08-versions-dialog");
        JsonNode vlist = evalTree("({items:document.querySelectorAll('#modalRoot .ver-item').length})");
        check("历史版本对话框：列出版本", vlist != null && vlist.path("items").asInt() >= 1, String.valueOf(vlist));
        app.js("(function(){var it=document.querySelector('#modalRoot .ver-item');if(it){var b=it.querySelector('[data-vcmp]');if(b)b.click();}})()");
        Thread.sleep(700);
        JsonNode cmp = evalTree("({body:!!document.querySelector('#modalRoot .diff-body'),ins:Array.from(document.querySelectorAll('#modalRoot .diff-body ins')).map(function(x){return x.textContent;}).join(''),delRows:document.querySelectorAll('#modalRoot .diff-body .dl.del').length,insRows:document.querySelectorAll('#modalRoot .diff-body .dl.ins').length})");
        check("历史版本对比当前：显示新增【版本对比】差异", cmp != null && cmp.path("body").asBoolean() && cmp.path("ins").asText().contains("版本对比") && cmp.path("delRows").asInt() >= 1 && cmp.path("insRows").asInt() >= 1, String.valueOf(cmp));
        shot("p2-09-version-diff");
        closeAllModals();
        Thread.sleep(300);
        app.js("G.Versions.open()");
        Thread.sleep(500);
        app.js("(function(){var it=document.querySelector('#modalRoot .ver-item');if(it){var b=it.querySelector('[data-vrest]');if(b)b.click();}})()");
        Thread.sleep(600);
        shot("p2-10-version-restore-confirm");
        clickModalPrimary();
        Thread.sleep(1100);
        String restored = app.js("G.Render.plainText(G.App.active())");
        check("恢复历史版本：文字回到版本 A 的内容", restored != null && !restored.contains("【版本对比】") && restored.contains("11 支队伍、24 名同学"));
        String verJson = app.js("window.__host.listVersions(G.App.active().id)");
        JsonNode varr = Json.treeOrNull(verJson);
        boolean hasRestore = false;
        String restoreId = "";
        String verAId = verA == null ? "" : verA.path("id").asText();
        if (varr != null && varr.isArray()) for (JsonNode v : varr) { if ("restore".equals(v.path("kind").asText())) { hasRestore = true; restoreId = v.path("id").asText(); } }
        check("恢复前自动创建「恢复前快照」", hasRestore && varr.size() >= 2, "versions=" + (varr == null ? 0 : varr.size()));
        String markRes = app.js("window.__host.updateVersionNote(" + GenesisApp.jsStr(activeId()) + "," + GenesisApp.jsStr(verAId) + ",'1','重要：发给老师审阅的版本')");
        String rv = app.js("window.__host.readVersion(" + GenesisApp.jsStr(activeId()) + "," + GenesisApp.jsStr(verAId) + ")");
        JsonNode rvj = Json.treeOrNull(rv);
        check("版本标记重要与备注", "true".equals(markRes) && rvj != null && rvj.path("meta").path("marked").asBoolean() && rvj.path("meta").path("note").asText().contains("发给老师审阅"), String.valueOf(rvj == null ? null : rvj.path("meta")));
        String delRes = !restoreId.isBlank() ? app.js("window.__host.deleteVersion(" + GenesisApp.jsStr(activeId()) + "," + GenesisApp.jsStr(restoreId) + ")") : "false";
        check("删除历史版本", "true".equals(delRes));
        shot("p2-11-after-restore");
    }

    // ============================================================
    // 自动保存与崩溃恢复（两阶段：crash → 强制终止进程；crash-recover → 重新启动恢复）
    // ============================================================
    private void stageCrash() throws Exception {
        Path work = work();
        app.js("G.App.newBlankDoc()");
        Thread.sleep(500);
        String dataUrl = makeDataUrl(300, 200, "png", new Color(24, 91, 212), new Color(255, 200, 90), "崩溃恢复用图");
        String r = app.js("(function(){var d=G.App.active();d.title='崩溃恢复测试文章';var m=JSON.parse(window.__host.addAssetFromDataUrl(d.id," + GenesisApp.jsStr(dataUrl) + ",'crash.png'));G.Images.insertImageNodes(d,[m],null);var n=null;d.nodes.forEach(function(x){if(G.isText(x)&&x.tag==='p'&&!n)n=x;});G.Edit.focusLeaf(d,n,0,0);document.execCommand('insertText',false,'崩溃恢复测试文字');G.Chrome.updateTitle();return d.id;})()");
        Thread.sleep(350);
        String docId = r != null ? r.split("\\|")[0] : "";
        docId = activeId();
        // 等待自动保存（默认停止输入约 1 秒后）
        long t0 = System.currentTimeMillis();
        Path draft = GenesisApp.paths.draftsDir.resolve(docId).resolve("draft.json");
        boolean saved = false;
        while (System.currentTimeMillis() - t0 < 6000) {
            if (Files.exists(draft)) { saved = true; break; }
            Thread.sleep(100);
        }
        long elapsed = System.currentTimeMillis() - t0;
        check("自动保存：停止输入后约 1 秒自动写入草稿", saved && elapsed < 3000, "draft=" + draft.getFileName() + " 用时约 " + elapsed + "ms");
        String autoInfo = app.js("document.getElementById('autosaveInfo').textContent + '|' + document.getElementById('saveText').textContent");
        check("状态栏显示草稿自动保存状态", autoInfo != null && autoInfo.contains("自动保存"), autoInfo);
        String draftJson = Files.exists(draft) ? Files.readString(draft, StandardCharsets.UTF_8) : "";
        check("草稿包含文档内容与图片资源", draftJson.contains("崩溃恢复测试文字") && draftJson.contains("crash.png") && Files.list(GenesisApp.paths.draftsDir.resolve(docId).resolve("assets")).count() >= 1);
        shot("p2-12-autosave");
        ObjectNode st = Json.obj();
        st.put("docId", docId);
        Files.writeString(work.resolve("crash-state.json"), Json.write(st), StandardCharsets.UTF_8);
        report.put("crashPrepared", true);
        // 模拟异常崩溃：直接终止进程（不执行正常退出清理）
        // 注意：报告先写入
    }

    private void stageCrashRecover() throws Exception {
        GenesisApp.projects.startup(new ArrayList<>());
        boolean rec = waitJs("G.App.docs.length>=1 && G.App.active() && G.Render.plainText(G.App.active()).indexOf('崩溃恢复测试文字')>=0", 12000);
        Thread.sleep(1500);
        JsonNode st = evalTree("(function(){var d=G.App.active();if(!d)return null;var imgs=Array.from(document.querySelectorAll('#paper img'));return {title:d.title,dirty:d.dirty,chapters:d.chapters.length,photos:d.photos.length,loaded:imgs.filter(function(i){return i.complete&&i.naturalWidth>0;}).length,missing:d.photos.filter(function(p){return G.Render.isMissingImg(d,p);}).length,text:G.Render.plainText(d)};})()");
        check("崩溃恢复：重新启动后自动恢复未保存的文章（文字 + 图片）", rec && st != null && st.path("text").asText().contains("崩溃恢复测试文字") && st.path("photos").asInt() == 1 && st.path("loaded").asInt() == 1 && st.path("missing").asInt() == 0 && st.path("dirty").asBoolean(), st == null ? "null" : ("title=" + st.path("title").asText() + " photos=" + st.path("photos").asInt() + " loaded=" + st.path("loaded").asInt()));
        shot("p2-13-crash-recovered");
        // 保存后草稿清理
        Path proj = work().resolve("崩溃恢复文章.geditor");
        String docId = activeId();
        GenesisApp.projects.setFilePathForTest(docId, proj.toString());
        app.js("G.App.saveActive(false)");
        boolean saved = false;
        for (int i = 0; i < 200; i++) {
            if (Files.exists(proj) && "1".equals(app.js("(function(){var d=G.App.active();return (d&&!d.dirty&&d.saveStatus==='saved')?'1':'0';})()"))) { saved = true; break; }
            Thread.sleep(150);
        }
        check("恢复后的文章可正常保存为工程", saved && Files.exists(proj));
        check("保存成功后清理草稿", !Files.exists(GenesisApp.paths.draftsDir.resolve(docId).resolve("draft.json")));
    }

    // ============================================================
    // 正常退出后的会话恢复（两阶段：session-a 保存并正常退出；session-b 新进程启动自动恢复）
    // ============================================================
    private Path sessionPathMarker() { return GenesisApp.paths.dataDir.resolve("selftest-session-path.txt"); }

    private void stageSessionA() throws Exception {
        Path prototype = samples().resolve("方寸之间_流程合段_起源图文编辑器.html");
        openHtmlExpectModal(prototype);
        clickModalPrimary();
        Thread.sleep(900);
        Path proj = work().resolve("会话恢复.geditor");
        Files.deleteIfExists(proj);
        String docId = activeId();
        GenesisApp.projects.setFilePathForTest(docId, proj.toString());
        app.js("G.App.saveActive(false)");
        boolean saved = false;
        for (int i = 0; i < 300; i++) {
            if (Files.exists(proj) && "1".equals(app.js("(function(){var d=G.App.active();return (d&&!d.dirty&&d.saveStatus==='saved')?'1':'0';})()"))) { saved = true; break; }
            Thread.sleep(150);
        }
        check("保存工程并保持打开（准备正常退出）", saved && Files.exists(proj), proj.toString());
        Files.writeString(sessionPathMarker(), proj.toAbsolutePath().toString(), StandardCharsets.UTF_8);
    }

    private void stageSessionB() throws Exception {
        Path proj = Path.of(Files.readString(sessionPathMarker(), StandardCharsets.UTF_8).trim());
        GenesisApp.projects.startup(new ArrayList<>());
        boolean restored = waitJs("G.App.docs.length>=1 && G.App.active() && G.App.active().meta.filePath === " + GenesisApp.jsStr(proj.toAbsolutePath().toString()), 12000);
        Thread.sleep(1500);
        JsonNode st = evalTree("(function(){var d=G.App.active();if(!d)return null;var imgs=Array.from(document.querySelectorAll('#paper img'));return {title:d.title,chapters:d.chapters.length,photos:d.photos.length,loaded:imgs.filter(function(i){return i.complete&&i.naturalWidth>0;}).length,missing:d.photos.filter(function(p){return G.Render.isMissingImg(d,p);}).length,dirty:d.dirty};})()");
        check("正常退出后重新启动：自动恢复上次打开的工程与标签", restored && st != null && st.path("chapters").asInt() == 10 && st.path("photos").asInt() == 20 && st.path("loaded").asInt() == 20 && st.path("missing").asInt() == 0 && !st.path("dirty").asBoolean(), String.valueOf(st));
        shot("session-restored");
    }

    // ============================================================
    // 性能测试：约 3 万字 + 100 张大图（约 200MB 资源）+ 100 步撤销 + 5 篇文档 + 保存/导出
    // ============================================================
    private void stagePerf() throws Exception {
        ObjectNode perf = Json.obj();
        report.set("perf", perf);
        Path work = work();
        app.js("G.App.newBlankDoc()");
        Thread.sleep(400);
        String docId = activeId();

        // 生成 100 张 1800×1350 JPEG（随机纹理，质量 0.95）
        long t0 = System.nanoTime();
        List<String> ids = new ArrayList<>();
        List<JsonNode> metasList = new ArrayList<>();
        long assetBytes = 0;
        for (int i = 0; i < 100; i++) {
            String meta = app.js("window.__host.createPerfAsset(" + GenesisApp.jsStr(docId) + ",1800,1350,0.95," + i + ")");
            JsonNode mj = meta == null ? null : Json.treeOrNull(meta);
            if (mj != null && mj.has("id")) { ids.add(mj.path("id").asText()); metasList.add(Json.tree(meta)); assetBytes += mj.path("size").asLong(); }
        }
        long genMs = (System.nanoTime() - t0) / 1_000_000;
        perf.put("imagesGenerated", ids.size());
        perf.put("assetsMB", Math.round(assetBytes / 1048576.0 * 10) / 10.0);
        perf.put("generateMs", genMs);
        check("性能测试数据：生成 100 张大图（合计约 " + Math.round(assetBytes / 1048576.0) + " MB）", ids.size() == 100 && assetBytes > 120L * 1024 * 1024, "assetsMB=" + (assetBytes / 1048576) + " genMs=" + genMs);

        // 组装 20 章 / 200 段 / 约 3.4 万字 / 100 图的文档
        String idsJson = Json.write(ids);
        String build = "(function(){var d=G.App.active();var metas=" + Json.write(metasList) + ";metas.forEach(function(m){G.Images.addAsset(d,m);});var ids=metas.map(function(m){return m.id;});function mkid(){return G.Model.newNodeId(d,'n');}" +
                "var sent='本次比赛采用环形赛道，各队需要依次完成多个任务点并保证车模稳定运行，成绩以实际用时为准。请各参赛队伍认真阅读比赛规则并提前做好调试准备。';" +
                "var chapters=[],par=0,imgIdx=0;var pStyle='margin:0 0 18px;font-size:16px;line-height:1.8;text-indent:2em;color:#1d1d1f;';" +
                "for(var ci=0;ci<20;ci++){var kids=[];var hStyle='margin:0 0 14px;font-size:20px;font-weight:700;color:#15467c;';" +
                "kids.push({id:mkid(),tag:'p',style:hStyle,orig:hStyle,text:'第 '+(ci+1)+' 章 性能测试章节标题'});" +
                "for(var pi=0;pi<10;pi++){var text='第 '+(ci+1)+'-'+(pi+1)+' 段：'+sent+sent+sent;kids.push({id:mkid(),tag:'p',style:pStyle,orig:pStyle,text:text});par++;" +
                "if(pi%2===1&&imgIdx<ids.length){kids.push({id:mkid(),tag:'section',style:'margin:22px 0;',kids:[{id:mkid(),style:'display:block;width:100%;height:auto;border-radius:6px;',pic:ids[imgIdx],alt:'性能测试图 '+(imgIdx+1)}]});imgIdx++;}}" +
                "chapters.push({id:mkid(),tag:'section',name:('0'+(ci+1))+' 性能测试章节 '+(ci+1),style:'padding:6px 20px 22px;',kids:kids});}" +
                "G.Model.remember(d);d.chapters=chapters;d.title='性能测试长文（3 万字 / 100 图）';G.Model.index(d);" +
                "var t=performance.now();G.Render.renderAll(d);var dt=performance.now()-t;G.Model.changed(d,'structure');" +
                "return JSON.stringify({ms:Math.round(dt),chars:G.Render.wordCount(d),paragraphs:par,images:imgIdx,chapters:chapters.length,htmlLen:document.getElementById('paper').innerHTML.length});})()";
        long tBuild = System.nanoTime();
        JsonNode built = Json.treeOrNull(app.js(build));
        long buildMs = (System.nanoTime() - tBuild) / 1_000_000;
        perf.set("build", built);
        perf.put("buildCallMs", buildMs);
        check("构建 20 章 / 200 段 / " + (built == null ? 0 : built.path("chars").asInt()) + " 字 / 100 图的长文并完成首次渲染", built != null && built.path("paragraphs").asInt() == 200 && built.path("images").asInt() == 100 && built.path("chars").asInt() >= 30000, String.valueOf(built) + " callMs=" + buildMs);

        // 自动保存草稿（停止输入约 1 秒后触发；首次需写入 100 张图片）
        Thread.sleep(350);
        long tAuto = System.currentTimeMillis();
        Path draftDir = GenesisApp.paths.draftsDir.resolve(docId);
        boolean draftOk = false;
        long draftMs = -1;
        for (int i = 0; i < 600; i++) {
            if (Files.exists(draftDir.resolve("draft.json"))) {
                try (var st = Files.list(draftDir.resolve("assets"))) { if (st.count() >= 100) { draftOk = true; break; } } catch (Exception ignored) { }
            }
            Thread.sleep(100);
        }
        draftMs = System.currentTimeMillis() - tAuto;
        long draftBytes = 0;
        if (draftOk) try (var st = Files.walk(draftDir)) { draftBytes = st.filter(Files::isRegularFile).mapToLong(p -> { try { return Files.size(p); } catch (Exception e) { return 0; } }).sum(); } catch (Exception ignored) { }
        perf.put("autosaveDraftMs", draftMs);
        perf.put("autosaveDraftMB", Math.round(draftBytes / 1048576.0 * 10) / 10.0);
        check("自动保存草稿：停止输入约 1 秒后触发，首次写入 100 张图片（约 " + Math.round(draftBytes / 1048576.0) + " MB）", draftOk, "draftMs=" + draftMs + " bytes=" + draftBytes);

        long tLoad = System.nanoTime();
        boolean loaded = waitJs("(function(){var im=document.querySelectorAll('#paper img');if(im.length!==100)return false;for(var i=0;i<im.length;i++){if(!(im[i].complete&&im[i].naturalWidth>0))return false;}return true;})()", 90000);
        long loadMs = (System.nanoTime() - tLoad) / 1_000_000;
        perf.put("imagesLoadedMs", loadMs);
        JsonNode domPerf = evalTree("({imgs:document.querySelectorAll('#paper img').length,missing:document.querySelectorAll('#paper .imgMissing').length,scrollH:document.getElementById('scroller').scrollHeight,paperH:document.querySelector('#paper main').offsetHeight,ce:document.querySelectorAll('#paper [contenteditable]').length})");
        perf.set("dom", domPerf);
        check("100 张大图在编辑区全部加载完成", loaded && domPerf != null && domPerf.path("imgs").asInt() == 100 && domPerf.path("missing").asInt() == 0, "loadMs=" + loadMs + " " + domPerf);
        shot("perf-01-long-article");
        JsonNode scr = Json.treeOrNull(app.js("(function(){var s=document.getElementById('scroller');var h=s.scrollHeight;var y0=s.scrollTop;var t=performance.now();s.scrollTop=Math.floor(h*0.5);var mid=s.scrollTop;s.scrollTop=h;void s.offsetHeight;var dt=performance.now()-t;s.scrollTop=y0;return JSON.stringify({h:h,mid:mid,ms:Math.round(dt*100)/100});})()"));
        perf.set("scroll", scr);
        Thread.sleep(500);
        check("长文滚动定位（50% / 100%）响应", scr != null && scr.path("mid").asInt() > 1000 && scr.path("ms").asDouble() < 500, String.valueOf(scr));
        app.js("(function(){var s=document.getElementById('scroller');s.scrollTop=Math.floor(s.scrollHeight*0.45);})()");
        Thread.sleep(500);
        shot("perf-02-middle");
        app.js("(function(){var s=document.getElementById('scroller');s.scrollTop=0;})()");

        // 输入延迟：在中间段落末尾连续输入 10 个字
        JsonNode typ = Json.treeOrNull(app.js("(function(){var d=G.App.active();var n=null;d.nodes.forEach(function(x){if(!n&&G.isText(x)&&x.tag==='p'&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('第 10-5 段：')===0)n=x;});if(!n)return JSON.stringify({err:'no node'});var len=G.Runs.plain(G.Runs.runsOf(n)).length;var t=performance.now();for(var i=0;i<10;i++){var cur=G.Runs.plain(G.Runs.runsOf(n)).length;G.Edit.focusLeaf(d,n,cur,cur);document.execCommand('insertText',false,'测');}var dt=performance.now()-t;return JSON.stringify({ms:Math.round(dt*100)/100,avg:Math.round(dt*10)/100,len:G.Runs.plain(G.Runs.runsOf(n)).length});})()"));
        perf.set("typing10", typ);
        check("连续输入 10 个字的平均处理延迟（段落同步 + 状态更新）", typ != null && typ.path("len").asInt() > 0 && typ.path("avg").asDouble() < 150, String.valueOf(typ));

        // 100 步编辑 + 100 步撤销 + 100 步重做
        JsonNode edit100 = Json.treeOrNull(app.js("(function(){var d=G.App.active();var ps=[];d.nodes.forEach(function(x){if(G.isText(x)&&x.tag==='p'&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('段：')>0&&x.tag==='p'&&/16px/.test(x.style||''))ps.push(x);});var t=performance.now();for(var i=0;i<100&&i<ps.length;i++){var n=ps[i];G.Edit.focusLeaf(d,n,0,0);document.execCommand('insertText',false,'◇');}var dt=performance.now()-t;return JSON.stringify({ms:Math.round(dt),count:G.Render.plainText(d).split('◇').length-1,steps:d.before.length});})()"));
        perf.set("edit100", edit100);
        check("连续 100 步编辑（100 个不同段落，各自形成一步撤销）", edit100 != null && edit100.path("count").asInt() == 100 && edit100.path("steps").asInt() >= 100, String.valueOf(edit100));
        JsonNode undo100 = Json.treeOrNull(app.js("(function(){var d=G.App.active();var t=performance.now();for(var i=0;i<100;i++){G.Model.undo(d);}var dt=performance.now()-t;return JSON.stringify({ms:Math.round(dt),mark:G.Render.plainText(d).split('◇').length-1,left:d.before.length,after:d.after.length});})()"));
        perf.set("undo100", undo100);
        check("连续撤销 100 步（每步还原一次并重绘编辑区）", undo100 != null && undo100.path("mark").asInt() == 0 && undo100.path("after").asInt() >= 100, String.valueOf(undo100));
        JsonNode redo100 = Json.treeOrNull(app.js("(function(){var d=G.App.active();var t=performance.now();for(var i=0;i<100;i++){G.Model.redo(d);}var dt=performance.now()-t;return JSON.stringify({ms:Math.round(dt),mark:G.Render.plainText(d).split('◇').length-1,after:d.after.length});})()"));
        perf.set("redo100", redo100);
        check("连续重做 100 步", redo100 != null && redo100.path("mark").asInt() == 100, String.valueOf(redo100));
        boolean rel = waitJs("(function(){var im=document.querySelectorAll('#paper img');if(im.length!==100)return false;for(var i=0;i<im.length;i++){if(!(im[i].complete&&im[i].naturalWidth>0))return false;}return true;})()", 60000);
        Thread.sleep(600);
        perf.put("imagesReloadAfterHistory", rel);
        shot("perf-03-after-history");

        // 保存约 200MB 工程
        Path proj = work.resolve("性能测试长文.geditor");
        Files.deleteIfExists(proj);
        GenesisApp.projects.setFilePathForTest(docId, proj.toString());
        long tSave = System.nanoTime();
        app.js("G.App.saveActive(false)");
        boolean saved = false;
        for (int i = 0; i < 2400; i++) {
            if (Files.exists(proj) && "1".equals(app.js("(function(){var d=G.App.active();return (d&&!d.dirty&&d.saveStatus==='saved')?'1':'0';})()"))) { saved = true; break; }
            Thread.sleep(100);
        }
        long saveMs = (System.nanoTime() - tSave) / 1_000_000;
        long projSize = Files.exists(proj) ? Files.size(proj) : 0;
        perf.put("saveMs", saveMs);
        perf.put("projectMB", Math.round(projSize / 1048576.0 * 10) / 10.0);
        check("保存约 200MB 工程文件（原子写入 .geditor）", saved && projSize > 150L * 1024 * 1024, "saveMs=" + saveMs + " sizeMB=" + (projSize / 1048576));

        // 重新打开该工程
        forceCloseActive();
        long tOpen = System.nanoTime();
        boolean reopened = openProjectWait(proj);
        long openCallMs = (System.nanoTime() - tOpen) / 1_000_000;
        boolean reloaded = waitJs("(function(){var im=document.querySelectorAll('#paper img');if(im.length!==100)return false;for(var i=0;i<im.length;i++){if(!(im[i].complete&&im[i].naturalWidth>0))return false;}return true;})()", 90000);
        long openTotalMs = (System.nanoTime() - tOpen) / 1_000_000;
        long usedMB = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1048576;
        perf.put("openCallMs", openCallMs);
        perf.put("openTotalMs", openTotalMs);
        perf.put("heapUsedMB", usedMB);
        JsonNode rs = evalTree("(function(){var d=G.App.active();return {chapters:d.chapters.length,photos:d.photos.length,texts:G.Render.plainText(d).length};})()");
        check("重新打开约 200MB 工程：模型与 100 张图片加载完成", reopened && reloaded && rs != null && rs.path("chapters").asInt() == 20 && rs.path("photos").asInt() == 100, "openCallMs=" + openCallMs + " openTotalMs=" + openTotalMs + " heapUsedMB=" + usedMB + " " + rs);

        // 5 篇文档同时打开 & 切换
        for (int i = 0; i < 4; i++) { app.js("G.App.newBlankDoc()"); Thread.sleep(250); }
        JsonNode tabs = evalTree("({docs:G.App.docs.length,tabs:document.querySelectorAll('#tabs .tab').length,active:document.querySelector('#tabs .tab.active .tab-title').textContent})");
        check("同时打开 5 篇文档（含 200MB 长文）", tabs != null && tabs.path("docs").asInt() == 5 && tabs.path("tabs").asInt() == 5, String.valueOf(tabs));
        shot("perf-04-five-docs");
        String perfDocId = docId;
        JsonNode sw = Json.treeOrNull(app.js("(function(){var id=" + GenesisApp.jsStr(perfDocId) + ";var d0=G.App.docs[0].id;var t=performance.now();var n=10;for(var i=0;i<n;i++){G.App.activateDoc(i%2===0?id:d0);}var dt=performance.now()-t;return JSON.stringify({avg:Math.round(dt/n*10)/10,active:G.App.active().id===id});})()"));
        perf.set("switch", sw);
        check("在 200MB 长文与普通文档之间切换 10 次", sw != null && sw.path("active").asBoolean() && sw.path("avg").asDouble() < 5000, String.valueOf(sw));
        Thread.sleep(900);

        // 导出单文件 HTML（压缩设置 80% / 最长边 1280）
        JsonNode exState = evalTree("(function(){var d=G.App.active();return {id:d.id,title:d.title};})()");
        String html = app.js("G.Render.writeArticle(G.App.active())");
        String plain = app.js("G.Render.plainText(G.App.active())");
        String css = app.js("G.App.active().exportCss||''");
        Path exOut = outDir.resolve("perf-export.html");
        long tEx = System.nanoTime();
        String rEx = GenesisApp.exports.coreSingleHtml(docId, html, exState == null ? "" : exState.path("title").asText(), Json.write(Json.obj("fileName", "perf", "quality", 0.8, "maxSide", 1280, "css", css)), exOut);
        long exMs = (System.nanoTime() - tEx) / 1_000_000;
        long exSize = Files.exists(exOut) ? Files.size(exOut) : 0;
        perf.put("exportHtmlMs", exMs);
        perf.put("exportHtmlMB", Math.round(exSize / 1048576.0 * 10) / 10.0);
        check("导出单文件 HTML（100 张图按 80% 质量 / 1280px 重编码并内嵌）", rEx != null && rEx.contains("\"ok\":true") && Files.size(exOut) > 1_000_000, "exportMs=" + exMs + " sizeMB=" + (exSize / 1048576.0));
        if (Files.exists(exOut)) Files.delete(exOut);

        // 关闭多余文档
        for (int i = 0; i < 5; i++) forceCloseActive();
        Thread.sleep(500);
        app.js("G.Render.drawPaper({chapters:[],editorCss:''});");
        Files.deleteIfExists(proj);
    }

    // ============================================================
    // 界面冒烟（截图与对话框检查）与快捷键（合成键盘事件）
    // ============================================================
    private void stageUi() throws Exception {
        app.js("G.Templates.applyTemplate(G.Templates.builtinAll()[0],'new')");
        waitJs("G.App.active() && G.App.active().chapters.length===10", 5000);
        Thread.sleep(1600);
        shot("ui-01-editor-template");
        // 文本选中 → 文字设置面板
        app.js("(function(){var d=G.App.active();var n=null;d.nodes.forEach(function(x){if(!n&&G.isText(x)&&x.tag==='p'&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('在这里写一段导语')>=0)n=x;});if(n){G.Edit.choose(d,n.id);G.Edit.focusLeaf(d,n,0,4);}})()");
        Thread.sleep(500);
        shot("ui-02-text-inspector");
        JsonNode ti = evalTree("({title:document.getElementById('panelTitle').textContent,hasFont:!!document.getElementById('fontFamily'),bold:!!document.getElementById('btnBold'),cmds:document.querySelectorAll('#inspector [data-cmd]').length})");
        check("右侧属性面板：点击段落显示文字/段落排版设置", ti != null && ti.path("title").asText().contains("段落") && ti.path("hasFont").asBoolean() && ti.path("bold").asBoolean() && ti.path("cmds").asInt() > 20, String.valueOf(ti));
        // 选中题图 → 图片设置面板
        app.js("(function(){var d=G.App.active();if(d.photos[0])G.Edit.choose(d,d.photos[0].id);})()");
        Thread.sleep(500);
        shot("ui-03-image-inspector");
        JsonNode ii = evalTree("({title:document.getElementById('panelTitle').textContent,photo:!!document.getElementById('selectedPhoto'),text:(document.getElementById('inspector').textContent||'').indexOf('替换图片')>=0})");
        check("右侧属性面板：点击图片显示图片设置（替换/宽度/圆角/裁剪/压缩）", ii != null && ii.path("photo").asBoolean() && ii.path("text").asBoolean(), String.valueOf(ii));
        // 表格单元格
        app.js("(function(){var d=G.App.active();var cell=null;d.nodes.forEach(function(x){if(!cell&&x.tag==='td')cell=x;});if(cell)G.Edit.choose(d,cell.id);})()");
        Thread.sleep(500);
        shot("ui-04-cell-inspector");
        JsonNode ci = evalTree("({title:document.getElementById('panelTitle').textContent,hasSort:!!document.getElementById('sortCol')})");
        check("右侧属性面板：点击表格单元格显示表格工具（行/列/合并/拆分/列宽/排序）", ci != null && ci.path("title").asText().contains("表格") && ci.path("hasSort").asBoolean(), String.valueOf(ci));
        // 下拉框统一外观（自定义箭头）与导入字体栈的友好显示
        JsonNode selLook = evalTree("(function(){var s=document.getElementById('sortCol');if(!s)return null;var cs=getComputedStyle(s);return {appearance:String(cs.webkitAppearance||cs.appearance||''),bg:cs.backgroundImage.indexOf('data:image/svg+xml')>=0,h:s.offsetHeight};})()");
        check("下拉框统一为自定义 SVG 箭头样式（去掉原生灰色控件外观）", selLook != null && "none".equals(selLook.path("appearance").asText()) && selLook.path("bg").asBoolean() && selLook.path("h").asInt() == 28, String.valueOf(selLook));
        forceCloseActive();
        Path prototypeUi = samples().resolve("方寸之间_流程合段_起源图文编辑器.html");
        openHtmlExpectModal(prototypeUi);
        clickModalPrimary();
        Thread.sleep(900);
        app.js("(function(){var d=G.App.active();var n=null;d.nodes.forEach(function(x){if(!n&&G.isText(x)&&x.tag==='p'&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('11 支队伍、24 名同学')>=0)n=x;});if(n){G.Edit.choose(d,n.id);G.Edit.focusLeaf(d,n,0,0);}})()");
        Thread.sleep(500);
        shot("ui-11-font-stack-prototype");
        JsonNode ff = evalTree("(function(){var s=document.getElementById('fontFamily');if(!s)return null;var o=s.options[s.selectedIndex];return {label:o?o.textContent:'',title:s.title.slice(0,56)};})()");
        check("导入文章的字体栈在字体下拉中显示为友好名称（而非原始长 CSS）", ff != null && ff.path("label").asText().startsWith("系统默认"), String.valueOf(ff));
        forceCloseActive();
        app.js("G.Templates.applyTemplate(G.Templates.builtinAll()[0],'new')");
        waitJs("G.App.active() && G.App.active().chapters.length===10", 5000);
        Thread.sleep(800);
        // 菜单
        app.js("G.Panels.openMenu('file', document.querySelector('#menubar [data-menu=\"file\"]'))");
        Thread.sleep(350);
        JsonNode menu = evalTree("({items:document.querySelectorAll('#menuRoot .menu-row').length})");
        shot("ui-05-menu-file");
        check("顶部「文件」菜单展开", menu != null && menu.path("items").asInt() >= 8, String.valueOf(menu));
        app.js("G.util.closeMenus()");
        // 导出对话框
        app.js("G.ExportUI.open()");
        Thread.sleep(500);
        shot("ui-06-export-dialog");
        JsonNode ex = evalTree("({cards:document.querySelectorAll('#modalRoot .exp-card').length,opts:!!document.getElementById('exportOpts')})");
        check("导出对话框列出 7 种导出方式与选项（质量/尺寸/宽度/清晰度）", ex != null && ex.path("cards").asInt() == 7 && ex.path("opts").asBoolean(), String.valueOf(ex));
        closeAllModals();
        // 设置 / 帮助 / 关于
        app.js("G.App.openSettingsDialog()");
        Thread.sleep(400);
        shot("ui-07-settings");
        check("设置对话框（默认宽度 / 自动保存间隔 / 导出质量）", "1".equals(app.js("(function(){return (document.getElementById('setWidth')&&document.getElementById('setAutosave')&&document.getElementById('setQuality'))?'1':'0';})()")));
        closeAllModals();
        app.js("G.App.showHelp()");
        Thread.sleep(350);
        shot("ui-08-help");
        check("使用说明对话框", "1".equals(app.js("(function(){var m=document.querySelector('#modalRoot .modal-body');return m&&m.textContent.indexOf('复制到公众号')>=0?'1':'0';})()")));
        closeAllModals();
        app.js("G.App.showAbout()");
        Thread.sleep(350);
        shot("ui-09-about");
        check("关于对话框", "1".equals(app.js("(function(){var m=document.querySelector('#modalRoot .modal-body');return m&&m.textContent.indexOf('版本 '+G.App.appInfo.version)>=0?'1':'0';})()")));
        closeAllModals();
        // 图片栏
        app.js("G.Panels.showLeftTab('gallery')");
        Thread.sleep(500);
        shot("ui-10-gallery-panel");
        app.js("G.Panels.showLeftTab('outline')");
        forceCloseActive();
    }

    private void stageKbd() throws Exception {
        Path prototype = samples().resolve("方寸之间_流程合段_起源图文编辑器.html");
        openHtmlExpectModal(prototype);
        clickModalPrimary();
        Thread.sleep(1000);
        // 1) Enter 分段（合成 keydown 事件，走编辑内核的键盘处理）
        String before = app.js("(function(){var d=G.App.active();var c=0;d.nodes.forEach(function(x){if(G.isText(x)&&x.tag==='p')c++;});return String(c);})()");
        app.js("(function(){var d=G.App.active();var n=null;d.nodes.forEach(function(x){if(!n&&G.isText(x)&&x.tag==='p'&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('11 支队伍、24 名同学')>=0)n=x;});G.Edit.focusLeaf(d,n,6,6);var el=G.Edit.leaf(n.id);el.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,cancelable:true}));})()");
        Thread.sleep(500);
        String afterEnter = app.js("(function(){var d=G.App.active();var c=0;d.nodes.forEach(function(x){if(G.isText(x)&&x.tag==='p')c++;});return String(c);})()");
        JsonNode split = evalTree("(function(){var d=G.App.active();var parts=[];d.nodes.forEach(function(x){if(G.isText(x)&&x.tag==='p'){var t=G.Runs.plain(G.Runs.runsOf(x));if(t.trim()==='2026 年'||t.trim().indexOf('12 月 6 日上午')===0)parts.push(t.slice(0,26));}});return parts;})()");
        check("键盘 Enter：在光标处把段落一分为二", Integer.parseInt(before) + 1 == Integer.parseInt(afterEnter) && split != null && split.size() >= 2, "paragraphs " + before + " → " + afterEnter + " " + split);
        // 2) 光标在段首按 Backspace 与上一段合并
        app.js("(function(){var d=G.App.active();var parts=[];d.nodes.forEach(function(x){if(G.isText(x)&&x.tag==='p')parts.push(x);});var idx=-1;parts.forEach(function(x,i){var t=G.Runs.plain(G.Runs.runsOf(x)).trim();if(t.indexOf('12 月 6 日上午')===0)idx=i;});if(idx<0)return;var n=parts[idx];G.Edit.focusLeaf(d,n,0,0);var el=G.Edit.leaf(n.id);var o=G.Edit.offsetsIn(el);var blk=G.Model.blockFor(d,n.id);var prev=G.Edit.prevBlockLeaf?G.Edit.prevBlockLeaf(d,n):null;window.__kbdDbg=JSON.stringify({o:o,txt:G.Runs.plain(G.Runs.runsOf(n)).slice(0,20),style:n.style,prevStyle:prev?prev.style:null,blockIsN:blk===n,prevTxt:prev?G.Runs.plain(G.Runs.runsOf(prev)).slice(0,20):null});el.dispatchEvent(new KeyboardEvent('keydown',{key:'Backspace',code:'Backspace',keyCode:8,which:8,bubbles:true,cancelable:true}));})()");
        Thread.sleep(500);
        String afterBack = app.js("(function(){var d=G.App.active();var c=0;d.nodes.forEach(function(x){if(G.isText(x)&&x.tag==='p')c++;});return String(c);})()");
        check("键盘 Backspace：在段首与上一段合并", afterBack.equals(before), "paragraphs " + afterEnter + " → " + afterBack + " dbg=" + app.js("window.__kbdDbg||''"));
        // 3) 文档级快捷键（编辑区失焦时由全局处理）
        app.js("(function(){if(document.activeElement&&document.activeElement.blur)document.activeElement.blur();})()");
        Thread.sleep(200);
        app.js("document.body.dispatchEvent(new KeyboardEvent('keydown',{key:'z',code:'KeyZ',ctrlKey:true,bubbles:true,cancelable:true}))");
        Thread.sleep(400);
        String undone = app.js("(function(){var d=G.App.active();var c=0;d.nodes.forEach(function(x){if(G.isText(x)&&x.tag==='p')c++;});return String(c);})()");
        check("快捷键 Ctrl+Z：撤销分段 / 合并", undone.equals(afterEnter) || undone.equals(before), "paragraphs=" + undone);
        app.js("document.body.dispatchEvent(new KeyboardEvent('keydown',{key:'y',code:'KeyY',ctrlKey:true,bubbles:true,cancelable:true}))");
        Thread.sleep(400);
        // Ctrl+P 阅读预览
        app.js("document.body.dispatchEvent(new KeyboardEvent('keydown',{key:'p',code:'KeyP',ctrlKey:true,bubbles:true,cancelable:true}))");
        Thread.sleep(500);
        check("快捷键 Ctrl+P：切换纯阅读预览", "1".equals(app.js("document.body.classList.contains('read')?'1':'0'")));
        app.js("document.body.dispatchEvent(new KeyboardEvent('keydown',{key:'p',code:'KeyP',ctrlKey:true,bubbles:true,cancelable:true}))");
        Thread.sleep(500);
        // Ctrl+F 查找
        app.js("document.body.dispatchEvent(new KeyboardEvent('keydown',{key:'f',code:'KeyF',ctrlKey:true,bubbles:true,cancelable:true}))");
        Thread.sleep(450);
        check("快捷键 Ctrl+F：打开查找栏", "1".equals(app.js("!document.getElementById('findBar').hidden?'1':'0'")));
        app.js("document.body.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',code:'Escape',keyCode:27,bubbles:true,cancelable:true}))");
        Thread.sleep(350);
        check("快捷键 Esc：关闭查找栏", "1".equals(app.js("document.getElementById('findBar').hidden?'1':'0'")));
        // Ctrl+E 导出对话框
        app.js("document.body.dispatchEvent(new KeyboardEvent('keydown',{key:'e',code:'KeyE',ctrlKey:true,bubbles:true,cancelable:true}))");
        Thread.sleep(450);
        check("快捷键 Ctrl+E：打开导出对话框", "1".equals(app.js("(document.querySelectorAll('#modalRoot .exp-card').length===7)?'1':'0'")));
        closeAllModals();
        // Ctrl+= / Ctrl+- 调整纸张宽度
        String w0 = app.js("String(G.App.active().state.paperWidth)");
        app.js("document.body.dispatchEvent(new KeyboardEvent('keydown',{key:'=',code:'Equal',ctrlKey:true,bubbles:true,cancelable:true}))");
        Thread.sleep(300);
        app.js("document.body.dispatchEvent(new KeyboardEvent('keydown',{key:'=',code:'Equal',ctrlKey:true,bubbles:true,cancelable:true}))");
        Thread.sleep(300);
        String w1 = app.js("String(G.App.active().state.paperWidth)");
        check("快捷键 Ctrl+= / Ctrl+-：放大 / 缩小预览纸张（20px 步进）", String.valueOf(Integer.parseInt(w0) + 40).equals(w1), w0 + " → " + w1);
        app.js("(function(){G.App.setPaperWidth(390);})()");
        Thread.sleep(200);
        // Ctrl+N 新建空白文章 / Ctrl+W 关闭
        String docs0 = app.js("String(G.App.docs.length)");
        app.js("document.body.dispatchEvent(new KeyboardEvent('keydown',{key:'n',code:'KeyN',ctrlKey:true,bubbles:true,cancelable:true}))");
        Thread.sleep(600);
        String docs1 = app.js("String(G.App.docs.length)");
        check("快捷键 Ctrl+N：新建空白文章标签", Integer.parseInt(docs1) == Integer.parseInt(docs0) + 1, docs0 + " → " + docs1);
        app.js("document.body.dispatchEvent(new KeyboardEvent('keydown',{key:'w',code:'KeyW',ctrlKey:true,bubbles:true,cancelable:true}))");
        Thread.sleep(500);
        clickModalButton("不保存");
        Thread.sleep(500);
        String docs2 = app.js("String(G.App.docs.length)");
        check("快捷键 Ctrl+W：关闭当前标签（未保存时提示保存/不保存）", docs2.equals(docs0), docs1 + " → " + docs2);
        // 4) 全局快捷键拦截检查：在编辑区聚焦时 keydown 不被误处理（由浏览器原生命令 / beforeinput 处理）
        String ev = app.js("(function(){var d=G.App.active();var n=null;d.nodes.forEach(function(x){if(!n&&G.isText(x)&&x.tag==='p'&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('11 支队伍')>=0)n=x;});if(!n)return 'none';G.Edit.focusLeaf(d,n,0,0);var leaf=G.Edit.leaf(n.id);var beforeLen=G.Runs.plain(G.Runs.runsOf(n)).length;var b=document.getElementById('btnBold');return JSON.stringify({focused:document.activeElement===leaf,beforeLen:beforeLen});})()");
        check("编辑区可聚焦输入（contenteditable 段落获得焦点）", ev != null && ev.contains("\"focused\":true"), ev);
        forceCloseActive();
    }

    // ============================================================
    // 真实键盘事件测试（JavaFX Robot 向 WebView 发送系统级按键）
    // ============================================================
    private void stageRobot() throws Exception {
        Path prototype = samples().resolve("方寸之间_流程合段_起源图文编辑器.html");
        openHtmlExpectModal(prototype);
        clickModalPrimary();
        Thread.sleep(1000);
        String p0 = app.js("(function(){var d=G.App.active();var c=0;d.nodes.forEach(function(x){if(G.isText(x)&&x.tag==='p')c++;});return String(c);})()");
        app.js("(function(){var d=G.App.active();var n=null;d.nodes.forEach(function(x){if(!n&&G.isText(x)&&x.tag==='p'&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('11 支队伍、24 名同学')>=0)n=x;});var len=G.Runs.plain(G.Runs.runsOf(n)).length;G.Edit.focusLeaf(d,n,len,len);})()");
        // 真实系统按键依赖窗口位于前台：临时置顶，避免测试期间键盘焦点被其它窗口抢走
        GenesisApp.fx(() -> { app.stage.setAlwaysOnTop(true); app.stage.toFront(); app.stage.requestFocus(); app.webView.requestFocus(); return null; });
        Thread.sleep(600);
        javafx.scene.robot.Robot robot = GenesisApp.fx(javafx.scene.robot.Robot::new);
        GenesisApp.fx(() -> {
            for (javafx.scene.input.KeyCode k : new javafx.scene.input.KeyCode[]{javafx.scene.input.KeyCode.DIGIT1, javafx.scene.input.KeyCode.DIGIT2, javafx.scene.input.KeyCode.DIGIT3, javafx.scene.input.KeyCode.ENTER}) {
                robot.keyPress(k); Thread.sleep(60); robot.keyRelease(k); Thread.sleep(120);
            }
            return null;
        });
        Thread.sleep(900);
        String t1 = app.js("(function(){var d=G.App.active();var t='';d.nodes.forEach(function(x){if(G.isText(x)&&x.tag==='p'&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('11 支队伍')>=0)t+=G.Runs.plain(G.Runs.runsOf(x));});return t;})()");
        String p1 = app.js("(function(){var d=G.App.active();var c=0;d.nodes.forEach(function(x){if(G.isText(x)&&x.tag==='p')c++;});return String(c);})()");
        check("真实键盘输入（系统按键 1、2、3 与 Enter）：文字进入正文并回车分段", t1 != null && t1.contains("123") && Integer.parseInt(p1) == Integer.parseInt(p0) + 1, "text=" + (t1 == null ? "null" : t1.substring(Math.max(0, t1.length() - 30))) + " paragraphs " + p0 + " → " + p1);
        shot("robot-01-after-typing");
        // 真实 Ctrl+Z：第一次撤销回车分段，第二次撤销键入的 123
        app.js("window.__keys=[];document.addEventListener('keydown',function(e){window.__keys.push((e.ctrlKey?'C-':'')+e.key+'|code='+e.code+'|kc='+e.keyCode+'|shift='+e.shiftKey+'@'+(e.target&&e.target.tagName));},true);");
        for (int i = 0; i < 2; i++) {
            GenesisApp.fx(() -> {
                robot.keyPress(javafx.scene.input.KeyCode.CONTROL); Thread.sleep(60);
                robot.keyPress(javafx.scene.input.KeyCode.Z); Thread.sleep(60); robot.keyRelease(javafx.scene.input.KeyCode.Z); Thread.sleep(60);
                robot.keyRelease(javafx.scene.input.KeyCode.CONTROL);
                return null;
            });
            Thread.sleep(800);
        }
        String t2 = app.js("(function(){var d=G.App.active();var t='';d.nodes.forEach(function(x){if(G.isText(x)&&x.tag==='p'&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('11 支队伍')>=0)t+=G.Runs.plain(G.Runs.runsOf(x));});return t;})()");
        String p2 = app.js("(function(){var d=G.App.active();var c=0;d.nodes.forEach(function(x){if(G.isText(x)&&x.tag==='p')c++;});return String(c);})()");
        boolean undoneTyping = t2 != null && !t2.contains("123") && p2.equals(p0);
        check("真实 Ctrl+Z（连按两次）：先撤销回车分段，再撤销键入的文字", undoneTyping, "text=" + (t2 == null ? "null" : t2.substring(Math.max(0, t2.length() - 24))) + " paragraphs=" + p2 + " keys=" + app.js("JSON.stringify(window.__keys||[])"));
        // 真实 Ctrl+Y 重做键入
        GenesisApp.fx(() -> {
            robot.keyPress(javafx.scene.input.KeyCode.CONTROL); Thread.sleep(60);
            robot.keyPress(javafx.scene.input.KeyCode.Y); Thread.sleep(60); robot.keyRelease(javafx.scene.input.KeyCode.Y); Thread.sleep(60);
            robot.keyRelease(javafx.scene.input.KeyCode.CONTROL);
            return null;
        });
        Thread.sleep(800);
        String t3 = app.js("(function(){var d=G.App.active();var t='';d.nodes.forEach(function(x){if(G.isText(x)&&x.tag==='p'&&G.Runs.plain(G.Runs.runsOf(x)).indexOf('11 支队伍')>=0)t+=G.Runs.plain(G.Runs.runsOf(x));});return t;})()");
        check("真实 Ctrl+Y：重做键入", t3 != null && t3.contains("123"));
        GenesisApp.fx(() -> { app.stage.setAlwaysOnTop(false); return null; });
    }

    // ============================================================
    // 首页与「新建」入口回归：真实点击事件验证欢迎页收起、空白文档可编辑
    // ============================================================
    private void stageWelcome() throws Exception {
        JsonNode w0 = evalTree("({visible:!document.getElementById('welcome').hidden,hasBtn:!!document.querySelector('#welcome [data-wl=\"new\"]')})");
        check("启动后显示首页欢迎页（含「新建空白文章」按钮）", w0 != null && w0.path("visible").asBoolean() && w0.path("hasBtn").asBoolean(), String.valueOf(w0));
        shot("welcome-01-home");
        // 1) 真实点击首页「新建空白文章」按钮
        app.js("document.querySelector('#welcome [data-wl=\"new\"]').click()");
        Thread.sleep(800);
        JsonNode s1 = evalTree("(function(){var d=G.App.active();return {docs:G.App.docs.length,welcomeHidden:document.getElementById('welcome').hidden,tabs:document.querySelectorAll('#tabs .tab').length,editable:document.querySelectorAll('#paper [data-key][contenteditable]').length,chapters:d?d.chapters.length:0,title:d?d.title:''};})()");
        check("点击首页「新建空白文章」：立即进入空白文档编辑界面（欢迎页收起、出现标签与可编辑段落）", s1 != null && s1.path("docs").asInt() == 1 && s1.path("welcomeHidden").asBoolean() && s1.path("tabs").asInt() == 1 && s1.path("editable").asInt() >= 1 && s1.path("chapters").asInt() >= 1, String.valueOf(s1));
        shot("welcome-02-blank-doc");
        String txt = app.js("(function(){var d=G.App.active();var n=null;d.nodes.forEach(function(x){if(!n&&G.isText(x))n=x;});G.Edit.focusLeaf(d,n,0,0);document.execCommand('insertText',false,'欢迎页新建后直接输入');return G.Render.plainText(d);})()");
        Thread.sleep(300);
        check("新建的空白文章可直接输入文字", txt != null && txt.contains("欢迎页新建后直接输入"), String.valueOf(txt));
        // 关闭（提示不保存）→ 回到首页
        app.js("G.App.closeDoc(G.App.active().id)");
        Thread.sleep(550);
        clickModalButton("不保存");
        Thread.sleep(650);
        JsonNode s2 = evalTree("({docs:G.App.docs.length,welcomeVisible:!document.getElementById('welcome').hidden})");
        check("关闭最后一篇未保存文章：选择「不保存」后回到欢迎页", s2 != null && s2.path("docs").asInt() == 0 && s2.path("welcomeVisible").asBoolean(), String.valueOf(s2));
        // 2) 首页状态下通过顶部菜单「文件 → 新建文章」
        app.js("document.querySelector('#menubar [data-menu=\"file\"]').click()");
        Thread.sleep(350);
        app.js("(function(){var rows=document.querySelectorAll('#menuRoot .menu-row');for(var i=0;i<rows.length;i++){if(rows[i].textContent.indexOf('新建文章')>=0){rows[i].click();return;}}})()");
        Thread.sleep(750);
        JsonNode s3 = evalTree("({docs:G.App.docs.length,welcomeHidden:document.getElementById('welcome').hidden,tabs:document.querySelectorAll('#tabs .tab').length,editable:document.querySelectorAll('#paper [data-key][contenteditable]').length})");
        check("首页状态下通过菜单「文件 → 新建文章」：欢迎页收起并进入编辑", s3 != null && s3.path("docs").asInt() == 1 && s3.path("welcomeHidden").asBoolean() && s3.path("tabs").asInt() == 1 && s3.path("editable").asInt() >= 1, String.valueOf(s3));
        String id1 = activeId();
        app.js("window.__genesisAPI.closeDoc(" + GenesisApp.jsStr(id1) + ")");
        GenesisApp.projects.closedDoc(id1);
        Thread.sleep(500);
        // 3) 首页状态下 Ctrl+N
        app.js("document.body.dispatchEvent(new KeyboardEvent('keydown',{key:'n',code:'KeyN',keyCode:78,ctrlKey:true,bubbles:true,cancelable:true}))");
        Thread.sleep(750);
        JsonNode s4 = evalTree("({docs:G.App.docs.length,welcomeHidden:document.getElementById('welcome').hidden,tabs:document.querySelectorAll('#tabs .tab').length})");
        check("首页状态下按 Ctrl+N 新建：欢迎页收起并出现新标签", s4 != null && s4.path("docs").asInt() == 1 && s4.path("welcomeHidden").asBoolean() && s4.path("tabs").asInt() == 1, String.valueOf(s4));
        String id2 = activeId();
        app.js("window.__genesisAPI.closeDoc(" + GenesisApp.jsStr(id2) + ")");
        GenesisApp.projects.closedDoc(id2);
        Thread.sleep(500);
        // 4) 首页状态下「粘贴 HTML 源代码」转换为文章
        app.js("document.querySelector('#welcome [data-wl=\"paste\"]').click()");
        Thread.sleep(450);
        app.js("(function(){var t=document.getElementById('pasteHtmlArea');t.value='<p style=\"color:#123456;font-size:16px;\">粘贴导入测试段落</p>';})()");
        clickModalPrimary();
        Thread.sleep(1300);
        JsonNode s5 = evalTree("({docs:G.App.docs.length,welcomeHidden:document.getElementById('welcome').hidden,text:G.App.active()?G.Render.plainText(G.App.active()):''})");
        check("首页粘贴 HTML 源代码转换：欢迎页收起并打开生成的文档", s5 != null && s5.path("docs").asInt() == 1 && s5.path("welcomeHidden").asBoolean() && s5.path("text").asText().contains("粘贴导入测试段落"), String.valueOf(s5));
        closeAllModals();
        shot("welcome-03-pasted-doc");
        forceCloseActive();
    }

    // ============================================================
    // 检查更新（v1.0.1 新增）：版本号、更新弹窗、忽略版本、手动检查反馈、自动检查开关
    // ============================================================
    private void stageUpdate() throws Exception {
        JsonNode v = evalTree("({appVer:G.App.appInfo.version,tag:document.getElementById('verTag').textContent,auto:!G.Bridge.getSettings().autoCheckUpdate===false,autoVal:G.Bridge.getSettings().autoCheckUpdate,testMode:G.Bridge.isTestMode()})");
        check("版本号与界面版本标签同步（当前 " + GenesisApp.VERSION + "）", v != null && GenesisApp.VERSION.equals(v.path("appVer").asText()) && ("v" + GenesisApp.VERSION).equals(v.path("tag").asText()), String.valueOf(v));
        check("默认开启「启动时自动检查更新」；自检模式下不触发自动联网检查", v != null && v.path("autoVal").asBoolean() && v.path("testMode").asBoolean(), String.valueOf(v));
        // 设置菜单包含「检查更新…」
        app.js("document.querySelector('#menubar [data-menu=\"settings\"]').click()");
        Thread.sleep(350);
        String menuText = app.js("(function(){return Array.from(document.querySelectorAll('#menuRoot .menu-row')).map(function(b){return b.textContent;}).join('|');})()");
        check("设置菜单包含「检查更新…」入口", menuText != null && menuText.contains("检查更新"), menuText);
        app.js("G.util.closeMenus()");
        Thread.sleep(150);
        // 模拟检测到新版本 → 更新弹窗
        String payload = Json.write(Json.obj(
                "currentVersion", GenesisApp.VERSION, "hasUpdate", true, "manual", false, "latestVersion", "1.2.0",
                "htmlUrl", "https://github.com/lsjkkll/qiyuan-editor/releases/tag/v1.2.0",
                "publishedAt", "2026-12-20T08:00:00Z",
                "name", "起源图文编辑器 v1.2.0",
                "notes", "## 更新内容\n- 修复若干已知问题\n- 新增示例功能",
                "assets", Json.arr()
        ).set("assets", Json.arr()));
        ObjectNode pl = (ObjectNode) Json.tree(payload);
        pl.withArray("assets").add(Json.obj("name", "GenesisEditor-Setup-1.2.0.exe", "url", "https://github.com/lsjkkll/qiyuan-editor/releases/download/v1.2.0/GenesisEditor-Setup-1.2.0.exe", "size", 95000000));
        pl.withArray("assets").add(Json.obj("name", "GenesisEditor-Portable-1.2.0-win-x64.zip", "url", "https://github.com/lsjkkll/qiyuan-editor/releases/download/v1.2.0/GenesisEditor-Portable-1.2.0-win-x64.zip", "size", 93000000));
        String payloadJson = Json.write(pl);
        app.js("window.__genesisAPI.onUpdateInfo(" + GenesisApp.jsStr(payloadJson) + ")");
        Thread.sleep(500);
        JsonNode dlg = evalTree("(function(){var m=document.querySelector('#modalRoot .update-modal');if(!m)return {open:false};return {open:true,head:m.querySelector('.upd-head').textContent,notes:m.querySelector('.upd-notes').textContent,tip:m.textContent,buttons:Array.from(m.querySelectorAll('.modal-foot .btn')).map(function(b){return b.textContent;})};})()");
        boolean dlgOk = dlg != null && dlg.path("open").asBoolean() && dlg.path("head").asText().contains("发现新版本 v1.2.0") && dlg.path("head").asText().contains("当前版本 v" + GenesisApp.VERSION) && dlg.path("notes").asText().contains("修复若干已知问题") && dlg.path("tip").asText().contains("GenesisEditor-Setup-1.2.0.exe") && dlg.path("buttons").toString().contains("下载更新") && dlg.path("buttons").toString().contains("稍后提醒") && dlg.path("buttons").toString().contains("忽略此版本");
        check("发现新版本时弹出更新对话框（版本对比 / 更新说明 / 安装包下载提示）", dlgOk, dlg == null ? "null" : dlg.toString());
        shot("update-01-dialog");
        clickModalButton("稍后提醒");
        Thread.sleep(350);
        check("「稍后提醒」关闭更新弹窗且不写入忽略记录", "1".equals(app.js("(function(){return (!document.querySelector('#modalRoot .update-modal')&&!G.Bridge.getSettings().ignoredUpdateVersion)?'1':'0';})()")));
        // 忽略此版本
        app.js("window.__genesisAPI.onUpdateInfo(" + GenesisApp.jsStr(payloadJson) + ")");
        Thread.sleep(450);
        clickModalButton("忽略此版本");
        Thread.sleep(450);
        check("「忽略此版本」记录到设置中", "1".equals(app.js("(function(){return G.Bridge.getSettings().ignoredUpdateVersion==='1.2.0'?'1':'0';})()")));
        app.js("window.__genesisAPI.onUpdateInfo(" + GenesisApp.jsStr(payloadJson) + ")");
        Thread.sleep(450);
        check("已忽略的版本不会在自动检查时再次弹窗", "1".equals(app.js("(document.querySelector('#modalRoot .update-modal')?'0':'1')")));
        String manualPayload = payloadJson.replace("\"manual\":false", "\"manual\":true");
        app.js("window.__genesisAPI.onUpdateInfo(" + GenesisApp.jsStr(manualPayload) + ")");
        Thread.sleep(450);
        JsonNode dlg2 = evalTree("({open:!!document.querySelector('#modalRoot .update-modal')})");
        check("手动检查不受「忽略此版本」影响，仍会提示新版本", dlg2 != null && dlg2.path("open").asBoolean(), String.valueOf(dlg2));
        clickModalButton("稍后提醒");
        Thread.sleep(300);
        app.js("G.Bridge.setSettings(JSON.stringify({ignoredUpdateVersion:''}))");
        // 手动检查：已是最新
        app.js("window.__genesisAPI.onUpdateInfo(" + GenesisApp.jsStr(Json.write(Json.obj("currentVersion", GenesisApp.VERSION, "hasUpdate", false, "manual", true, "latestVersion", GenesisApp.VERSION, "htmlUrl", "https://github.com/lsjkkll/qiyuan-editor/releases/tag/v" + GenesisApp.VERSION))) + ")");
        Thread.sleep(400);
        JsonNode toast = evalTree("({text:document.getElementById('toast').textContent,hidden:document.getElementById('toast').hidden,modal:!!document.querySelector('#modalRoot .update-modal')})");
        check("手动检查更新且已是最新版本：提示「当前已是最新版本」", toast != null && !toast.path("hidden").asBoolean() && toast.path("text").asText().contains("当前已是最新版本 v" + GenesisApp.VERSION) && !toast.path("modal").asBoolean(), String.valueOf(toast));
        // 手动检查失败
        app.js("window.__genesisAPI.onUpdateInfo(" + GenesisApp.jsStr(Json.write(Json.obj("currentVersion", GenesisApp.VERSION, "hasUpdate", false, "manual", true, "error", "GitHub 返回 HTTP 403"))) + ")");
        Thread.sleep(450);
        JsonNode errDlg = evalTree("(function(){var box=document.querySelector('#modalRoot .modal-box');var m=document.querySelector('#modalRoot .modal-body');return {title:box&&box.querySelector('h2')?box.querySelector('h2').textContent:'',text:m?m.textContent:'',btns:Array.from(document.querySelectorAll('#modalRoot .modal-foot .btn')).map(function(b){return b.textContent;})};})()");
        check("手动检查更新失败：弹窗说明原因并可打开 Releases 页面", errDlg != null && errDlg.path("title").asText().contains("检查更新失败") && errDlg.path("text").asText().contains("HTTP 403") && errDlg.path("btns").toString().contains("打开 Releases 页面"), errDlg == null ? "null" : errDlg.toString());
        shot("update-02-error-dialog");
        closeAllModals();
        // 设置对话框：自动检查更新开关可保存
        app.js("G.App.openSettingsDialog()");
        Thread.sleep(400);
        JsonNode setDlg = evalTree("(function(){var c=document.getElementById('setAutoUpdate');return {exists:!!c,checked:c?c.checked:false};})()");
        check("设置对话框包含「启动时自动检查更新」开关（默认开启）", setDlg != null && setDlg.path("exists").asBoolean() && setDlg.path("checked").asBoolean(), String.valueOf(setDlg));
        shot("update-03-settings");
        app.js("(function(){document.getElementById('setAutoUpdate').checked=false;})()");
        clickModalButton("保存设置");
        Thread.sleep(350);
        boolean offOk = "1".equals(app.js("(G.Bridge.getSettings().autoCheckUpdate===false)?'1':'0'"));
        app.js("G.App.openSettingsDialog()");
        Thread.sleep(350);
        boolean shownOff = "1".equals(app.js("(document.getElementById('setAutoUpdate')&&!document.getElementById('setAutoUpdate').checked)?'1':'0'"));
        app.js("(function(){document.getElementById('setAutoUpdate').checked=true;})()");
        clickModalButton("保存设置");
        Thread.sleep(300);
        boolean onOk = "1".equals(app.js("(G.Bridge.getSettings().autoCheckUpdate===true)?'1':'0'"));
        check("自动检查更新开关：关闭 / 重新开启均可保存并回显", offOk && shownOff && onOk, "off=" + offOk + " shownOff=" + shownOff + " on=" + onOk);
    }

    // ============================================================
    // 数据可靠性回归（v1.0.2）：对应独立代码审查发现的 P0/P1 问题
    // ============================================================
    private void stageReliability() throws Exception {
        Path work = work();
        // ---------- 1) 设置持久化（P1-01） ----------
        JsonNode st0 = evalTree("({dw:G.App.settings.defaultWidth,as:G.App.settings.autosaveDelay,eq:G.App.settings.exportQuality,au:G.App.settings.autoCheckUpdate,dir:G.App.settings.dataDir||''})");
        check("启动后前端读取到完整设置（默认宽度/自动保存间隔/导出质量/自动检查更新）", st0 != null && st0.path("dw").asInt() == 390 && st0.path("as").asInt() == 1000 && Math.abs(st0.path("eq").asDouble() - 0.92) < 0.001 && st0.path("au").asBoolean() && st0.path("dir").asText().length() > 0, String.valueOf(st0));
        app.js("G.Bridge.setSettings(JSON.stringify({defaultWidth:430, autosaveDelay:4200, exportQuality:0.75}))");
        app.js("window.__genesisAPI.boot(JSON.stringify(G.Bridge.getSettings()))");
        Thread.sleep(150);
        JsonNode st1 = evalTree("({dw:G.App.settings.defaultWidth,as:G.App.settings.autosaveDelay,eq:G.App.settings.exportQuality,dir:G.App.settings.dataDir?true:false})");
        check("修改设置后模拟重启 boot：默认宽度 430 / 自动保存 4200ms / 导出质量 0.75 全部生效", st1 != null && st1.path("dw").asInt() == 430 && st1.path("as").asInt() == 4200 && Math.abs(st1.path("eq").asDouble() - 0.75) < 0.001 && st1.path("dir").asBoolean(), String.valueOf(st1));
        app.js("G.App.newBlankDoc()");
        Thread.sleep(250);
        JsonNode nw = evalTree("({w:G.App.active().state.paperWidth})");
        check("新建文章使用设置中的默认预览宽度（430px）", nw != null && nw.path("w").asInt() == 430, String.valueOf(nw));
        app.js("G.Bridge.setSettings(JSON.stringify({defaultWidth:390, autosaveDelay:1000, exportQuality:0.92}))");
        app.js("window.__genesisAPI.boot(JSON.stringify(G.Bridge.getSettings()))");

        // ---------- 2) 保存期间继续编辑不丢新内容 + 保存/草稿串行写队列 + 请求 ID 回执（P0-01） ----------
        String docA = activeId();
        String q1 = app.js("(function(){var d=G.App.active();window.__q={d:d,scalls:[],acalls:[],orig:G.Bridge.saveDoc,origA:G.Bridge.autosave};var Q=window.__q;" +
                "Q.v0=(G.Bridge.listVersions(d.id)||[]).length;" +
                "G.Bridge.saveDoc=function(id,as,job){Q.scalls.push({id:id,as:as,job:job});return true;};" +
                "G.Bridge.autosave=function(id,json,state,job){Q.acalls.push({id:id,job:job});return true;};" +
                "d.title='可靠性测试文档';d.chapters[0].kids[0].text='初始内容';delete d.chapters[0].kids[0].runs;G.Render.renderAll(d);G.Model.changed(d,'structure');" +
                "var p1=G.App.saveDoc(d,false);var job1=Q.scalls[0]?Q.scalls[0].job:null;" +
                "var n=d.nodes.get(d.chapters[0].kids[0].id);G.Edit.focusLeaf(d,n,0,0);document.execCommand('insertText',false,'【保存中新增】');" +
                // 请求 ID 不匹配（过期/伪造）的回执必须被忽略
                "G.App.onSaveResult(d.id,true,'X:/fake/wrong-id.geditor','','w-does-not-exist');var wrongIgnored=!d.meta.filePath;" +
                "G.App.onSaveResult(d.id,true,'X:/fake/first.geditor','',job1);" +
                "var v1=(G.Bridge.listVersions(d.id)||[]).length;" +
                "var afterOld={dirty:d.dirty,text:G.Render.plainText(d),wrongIgnored:wrongIgnored,vers:v1-Q.v0};" +
                "G.App.saveDoc(d,false);" +                              // job2 开始（内容：初始内容+【保存中新增】）
                "G.Edit.focusLeaf(d,n,0,0);document.execCommand('insertText',false,'【第二次】');" +
                "G.App.saveDoc(d,false);" +                              // job3 排队（内容含【第二次】）
                "return JSON.stringify({afterOld:afterOld,queuedCalls:Q.scalls.length,uniqueIds:Q.scalls.length===2&&!!Q.scalls[0].job&&!!Q.scalls[1].job&&Q.scalls[0].job!==Q.scalls[1].job});" +
                "})()");
        JsonNode qj1 = Json.treeOrNull(q1);
        boolean oldKept = qj1 != null && qj1.path("afterOld").path("dirty").asBoolean() && qj1.path("afterOld").path("text").asText().contains("【保存中新增】") && qj1.path("afterOld").path("wrongIgnored").asBoolean();
        check("保存期间继续输入：旧版本保存完成不会把新修改标记为已保存（保持 dirty，新文字保留）；请求 ID 不匹配的回执被忽略", oldKept, q1);
        check("历史版本按写入快照记录：保存期间继续输入时，较早版本保存成功仍生成对应版本", qj1 != null && qj1.path("afterOld").path("vers").asInt() == 1, q1);
        Thread.sleep(200);
        app.js("(function(){var Q=window.__q;Q.scalls[1]&&G.App.onSaveResult(Q.d.id,true,'X:/fake/first.geditor','',Q.scalls[1].job);})()");
        Thread.sleep(250);
        String q3 = app.js("(function(){var Q=window.__q,d=Q.d;var job3=Q.scalls[2]?Q.scalls[2].job:'none';" +
                "G.App.onSaveResult(d.id,true,'X:/fake/first.geditor','',job3);var v2=(G.Bridge.listVersions(d.id)||[]).length;" +
                "var res={scalls:Q.scalls.length,acalls:Q.acalls.length,dirtyFinal:d.dirty,finalStatus:d.saveStatus,vers2:v2-Q.v0,text:G.Render.plainText(d)};" +
                "G.Bridge.saveDoc=Q.orig;G.Bridge.autosave=Q.origA;delete window.__q;return JSON.stringify(res);})()");
        JsonNode qj3 = Json.treeOrNull(q3);
        boolean queueOk = qj1 != null && qj1.path("queuedCalls").asInt() == 2 && qj1.path("uniqueIds").asBoolean()
                && qj3 != null && qj3.path("scalls").asInt() == 3 && qj3.path("acalls").asInt() == 0 && !qj3.path("dirtyFinal").asBoolean() && "saved".equals(qj3.path("finalStatus").asText()) && qj3.path("text").asText().contains("【第二次】");
        check("保存请求排队：保存进行中再次保存不并发提交，各请求带唯一 ID，上一次完成后自动继续并最终保存最新内容", queueOk, q1 + " || " + q3);
        check("历史版本不重复：三个不同内容版本各生成 1 个快照（共 3 个）", qj3 != null && qj3.path("vers2").asInt() == 3, q3);
        String s1 = app.js("(function(){var d=G.App.active();window.__s={d:d,log:[],orig:G.Bridge.saveDoc,origA:G.Bridge.autosave};var S=window.__s;" +
                "G.Bridge.saveDoc=function(id,as,job){S.log.push('save');S.saveJob=job;return true;};" +
                "G.Bridge.autosave=function(id,json,state,job){S.log.push('auto');S.autoJob=job;return true;};" +
                "d.chapters[0].kids[0].text='草稿与保存串行';G.Model.changed(d,'text');" +
                "G.App.runAutosave(d);G.App.saveDoc(d,false);return JSON.stringify({log:S.log.slice()});})()");
        Thread.sleep(200);
        app.js("(function(){var S=window.__s;G.App.onAutosaveResult(S.d.id,true,'12:00:00','',S.autoJob);})()");
        Thread.sleep(250);
        String s3 = app.js("(function(){var S=window.__s;G.App.onSaveResult(S.d.id,true,'X:/fake/serial.geditor','',S.saveJob);" +
                "var res={log:S.log.slice(),dirty:S.d.dirty,status:S.d.saveStatus};G.Bridge.saveDoc=S.orig;G.Bridge.autosave=S.origA;delete window.__s;return JSON.stringify(res);})()");
        JsonNode sj1 = Json.treeOrNull(s1), sj3 = Json.treeOrNull(s3);
        boolean serialOk = sj1 != null && sj1.path("log").size() == 1 && "auto".equals(sj1.path("log").get(0).asText())
                && sj3 != null && sj3.path("log").size() == 2 && "auto".equals(sj3.path("log").get(0).asText()) && "save".equals(sj3.path("log").get(1).asText()) && !sj3.path("dirty").asBoolean();
        check("自动草稿与手动保存共用同一写队列：草稿在途时保存排队等待，草稿完成后才提交保存（不并发写盘）", serialOk, s1 + " || " + s3);
        app.js("(function(){var d=G.App.active();d.meta.filePath=null;d.meta.fileName=null;d.dirty=true;d.saveStatus='new';d.rev=(d.rev||0)+1;})()");

        // ---------- 3) 历史版本全量签名（P1-03） ----------
        String hv = app.js("(function(){var d=G.App.active();var du=arguments[0];var base=(G.Bridge.listVersions(d.id)||[]).length;" +
                "G.Versions.create(d,'manual','初始');var n1=(G.Bridge.listVersions(d.id)||[]).length;" +
                "var meta=JSON.parse(window.__host.addAssetFromDataUrl(d.id,du,'hist.png'));" +
                "G.Images.addAsset(d,meta);var img={id:G.Model.newNodeId(d,'n'),style:'display:block;width:100%;',pic:meta.id,alt:'历史图'};d.chapters[0].kids.push(img);G.Model.index(d);" +
                "G.Versions.onSaved(d);var n2=(G.Bridge.listVersions(d.id)||[]).length;" +
                "d.chapters[0].kids[0].style='color:#c0392b;font-size:18px;';" +
                "G.Versions.onSaved(d);var n3=(G.Bridge.listVersions(d.id)||[]).length;" +
                "d.title='改名后的标题';" +
                "G.Versions.onSaved(d);var n4=(G.Bridge.listVersions(d.id)||[]).length;" +
                "G.Versions.onSaved(d);var n5=(G.Bridge.listVersions(d.id)||[]).length;" +
                "return JSON.stringify({base:base,n1:n1,n2:n2,n3:n3,n4:n4,n5:n5});})(" + GenesisApp.jsStr(makeDataUrl(120, 80, "png", new Color(24, 91, 212), new Color(120, 200, 250), "hist")) + ")");
        JsonNode h = Json.treeOrNull(hv);
        int hb = h == null ? 0 : h.path("base").asInt();
        boolean histOk = h != null && h.path("n1").asInt() == hb + 1 && h.path("n2").asInt() == hb + 2 && h.path("n3").asInt() == hb + 3 && h.path("n4").asInt() == hb + 4 && h.path("n5").asInt() == hb + 4;
        check("历史版本签名覆盖全量内容：换图 / 改段落样式 / 改标题都会生成新版本，无变化不重复生成", histOk, hv);

        // ---------- 4) 分享副本（P1-07）/ 粘贴包不覆盖（P0-07）/ BMP 转 PNG（P2-04） ----------
        JsonNode orph = Json.treeOrNull(app.js("(function(){var d=G.App.active();var m=JSON.parse(window.__host.addAssetFromDataUrl(d.id," + GenesisApp.jsStr(makeDataUrl(160, 100, "png", new Color(180, 62, 53), new Color(250, 200, 150), "orphan")) + ",'未使用图片.png'));G.Images.addAsset(d,m);return JSON.stringify({id:m.id,assets:Object.keys(d.assets).length,photos:d.photos.length});})()"));
        Path slimPath = work.resolve("分享副本.geditor");
        Files.deleteIfExists(slimPath);
        String slimRes = GenesisApp.projects.slimCopyTo(docA, slimPath);
        JsonNode sr = Json.treeOrNull(slimRes);
        boolean slimOk = sr != null && sr.path("ok").asBoolean(false) && Files.exists(slimPath) && orph != null;
        int slimAssets = 0;
        if (slimOk) {
            try (ZipFile zip = new ZipFile(slimPath.toFile())) {
                var en = zip.entries();
                while (en.hasMoreElements()) if (en.nextElement().getName().startsWith("assets/")) slimAssets++;
                JsonNode mf = Json.tree(new String(zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes(), StandardCharsets.UTF_8));
                slimOk = mf.path("assets").size() == 1 && "share".equals(mf.path("sourceType").asText());
            }
        }
        check("导出分享副本：只保留正文使用的 1 张图片，移除未使用的图片资源（原文档/内存不受影响）", slimOk && slimAssets == 1 && orph != null && orph.path("assets").asInt() >= 2, slimRes);

        Path pk = work.resolve("paste-kit-test");
        if (Files.exists(pk)) { try (var st = Files.walk(pk)) { st.sorted(java.util.Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) { } }); } }
        Files.createDirectories(pk);
        Path oldZip = pk.resolve("测试文章_公众号粘贴版.zip");
        Files.writeString(oldZip, "OLDZIP-CONTENT", StandardCharsets.UTF_8);
        app.js("(function(){var d=G.App.active();d.title='测试文章';})()");
        String htmlNow = app.js("G.Render.writeArticle(G.App.active())");
        String plainNow = app.js("G.Render.plainText(G.App.active())");
        String kit1 = GenesisApp.exports.corePasteKit(docA, htmlNow, "测试文章", plainNow, pk);
        String kit2 = GenesisApp.exports.corePasteKit(docA, htmlNow, "测试文章", plainNow, pk);
        JsonNode k1 = Json.treeOrNull(kit1), k2 = Json.treeOrNull(kit2);
        boolean oldIntact = Files.exists(oldZip) && Files.readString(oldZip, StandardCharsets.UTF_8).equals("OLDZIP-CONTENT");
        Path dir1 = k1 != null && k1.path("ok").asBoolean(false) ? Path.of(k1.path("path").asText()) : null;
        Path dir2 = k2 != null && k2.path("ok").asBoolean(false) ? Path.of(k2.path("path").asText()) : null;
        boolean kitOk = k1 != null && k1.path("ok").asBoolean(false) && k2 != null && k2.path("ok").asBoolean(false) && oldIntact
                && dir1 != null && dir2 != null && dir1.getFileName().toString().endsWith("_2") && dir2.getFileName().toString().endsWith("_3");
        if (kitOk) {
            for (Path d : new Path[]{dir1, dir2}) {
                Path zf = pk.resolve(d.getFileName().toString() + ".zip");
                try (ZipFile z = new ZipFile(zf.toFile())) { kitOk = kitOk && z.size() >= 4; }
            }
            // 已有旧 zip（占位内容）必须原封不动；第一次导出的 _2 文件夹与 zip 也不能被第二次导出覆盖
            kitOk = kitOk && Files.exists(oldZip) && Files.readString(oldZip, StandardCharsets.UTF_8).equals("OLDZIP-CONTENT")
                    && Files.isDirectory(dir1) && Files.exists(pk.resolve(dir1.getFileName().toString() + ".zip"));
        }
        check("公众号粘贴包：不覆盖已有旧 zip 与同名文件夹（依次递增 _2、_3），旧 zip 原样保留，新 zip 为完整可读压缩包", kitOk, kit1 + " || " + kit2);

        java.awt.image.BufferedImage bmpImg = new java.awt.image.BufferedImage(64, 48, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var bg = bmpImg.createGraphics(); bg.setColor(new Color(20, 140, 160)); bg.fillRect(0, 0, 64, 48); bg.dispose();
        java.io.ByteArrayOutputStream bbo = new java.io.ByteArrayOutputStream(); javax.imageio.ImageIO.write(bmpImg, "bmp", bbo);
        String bmpUrl = "data:image/bmp;base64," + Base64.getEncoder().encodeToString(bbo.toByteArray());
        JsonNode bm = Json.treeOrNull(app.js("window.__host.addAssetFromDataUrl(" + GenesisApp.jsStr(docA) + "," + GenesisApp.jsStr(bmpUrl) + ",'旧图.bmp')"));
        check("BMP 图片导入时自动无损转换为 PNG（可在编辑区与导出中正常显示）", bm != null && "image/png".equals(bm.path("mime").asText()) && bm.path("width").asInt() == 64 && bm.path("height").asInt() == 48, String.valueOf(bm));
        forceCloseActive();

        // ---------- 5) 工程副本隔离 & 同一文件重复打开（P0-03） ----------
        app.js("G.App.newBlankDoc()"); Thread.sleep(300);
        String cid = activeId();
        app.js("(function(){var d=G.App.active();d.title='副本隔离测试';d.chapters[0].kids[0].text='原始段落';G.Render.renderAll(d);G.Model.changed(d,'structure');})()");
        Path copyA = work.resolve("副本A.geditor"), copyB = work.resolve("副本B.geditor");
        Files.deleteIfExists(copyA); Files.deleteIfExists(copyB);
        GenesisApp.projects.setFilePathForTest(cid, copyA.toString());
        app.js("G.App.saveActive(false)");
        boolean savedA = false;
        for (int i = 0; i < 200; i++) { if (Files.exists(copyA) && "1".equals(app.js("(function(){var d=G.App.active();return (d&&!d.dirty&&d.saveStatus==='saved')?'1':'0';})()"))) { savedA = true; break; } Thread.sleep(100); }
        check("准备工程副本测试文件（保存副本 A）", savedA);
        forceCloseActive();
        Files.copy(copyA, copyB, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        boolean oa = openProjectWait(copyA);
        String idA = activeId();
        app.js("(function(){var d=G.App.active();var n=d.nodes.get(d.chapters[0].kids[0].id);G.Edit.focusLeaf(d,n,0,0);document.execCommand('insertText',false,'【A的未保存修改】');})()");
        Thread.sleep(300);
        GenesisApp.projects.openPathSync(copyB.toAbsolutePath().toString(), false);
        boolean ob = waitJs("G.App.docs.length===2 && G.App.active() && G.App.active().meta.filePath === " + GenesisApp.jsStr(copyB.toAbsolutePath().toString()), 12000);
        String idB = activeId();
        JsonNode iso = evalTree("(function(){var a=G.App.docs.filter(function(d){return d.id===" + GenesisApp.jsStr(idA) + ";})[0];var b=G.App.active();return {aExists:!!a,aDirty:a?a.dirty:false,aText:a?G.Render.plainText(a):'',bText:b?G.Render.plainText(b):'',aPath:a&&a.meta.filePath?a.meta.filePath.split(/[\\\\/]/).pop():'',bPath:b&&b.meta.filePath?b.meta.filePath.split(/[\\\\/]/).pop():''};})()");
        check("打开与正在编辑文章同内部 ID 的工程副本：分配独立文档 ID 并新建标签，不覆盖原文章及其未保存修改", oa && ob && idA != null && !idA.equals(idB) && iso != null && iso.path("aExists").asBoolean() && iso.path("aDirty").asBoolean() && iso.path("aText").asText().contains("【A的未保存修改】") && !iso.path("bText").asText().contains("【A的未保存修改】") && "副本A.geditor".equals(iso.path("aPath").asText()) && "副本B.geditor".equals(iso.path("bPath").asText()), String.valueOf(iso));
        app.js("G.App.saveActive(false)");
        boolean savedB = false;
        for (int i = 0; i < 200; i++) { if ("1".equals(app.js("(function(){var d=G.App.active();return (d&&!d.dirty&&d.saveStatus==='saved')?'1':'0';})()"))) { savedB = true; break; } Thread.sleep(100); }
        String bDocId = "";
        try (ZipFile zip = new ZipFile(copyB.toFile())) { JsonNode dj = Json.tree(new String(zip.getInputStream(zip.getEntry("document.json")).readAllBytes(), StandardCharsets.UTF_8)); bDocId = dj.path("docId").asText(""); }
        check("副本 B 保存后写入独立文档 ID，不影响原副本 A 文件与会话", savedB && idB != null && idB.equals(bDocId) && !idB.equals(idA), "bDocId=" + bDocId);
        GenesisApp.projects.openPathSync(copyA.toAbsolutePath().toString(), false);
        Thread.sleep(700);
        JsonNode same = evalTree("(function(){var a=G.App.docs.filter(function(d){return d.id===" + GenesisApp.jsStr(idA) + ";})[0];return {docs:G.App.docs.length,activeIsA:G.App.activeId===" + GenesisApp.jsStr(idA) + ",aDirty:a?a.dirty:false,aText:a?G.Render.plainText(a):''};})()");
        check("重复打开同一个工程文件：直接切换到已有标签，不重新加载、不丢失未保存修改", same != null && same.path("docs").asInt() == 2 && same.path("activeIsA").asBoolean() && same.path("aDirty").asBoolean() && same.path("aText").asText().contains("【A的未保存修改】"), String.valueOf(same));
        // 另存为到已在另一标签打开的工程文件：拒绝覆盖
        String ref = GenesisApp.projects.saveCopyForTest(idA, copyB.toString());
        JsonNode rj = Json.treeOrNull(ref);
        check("另存为到正在另一个标签中编辑的工程文件：拒绝覆盖并提示", rj != null && !rj.path("ok").asBoolean(true) && rj.path("error").asText().contains("另一个标签"), ref);
        // 另存为到新文件：分叉出独立文件标识，再次保存标识保持稳定；原文件标识不被改动
        Path forkPath = work.resolve("另存分叉.geditor");
        Files.deleteIfExists(forkPath);
        String fork1 = GenesisApp.projects.saveCopyForTest(idA, forkPath.toString());
        String fork2 = GenesisApp.projects.saveCopyForTest(idA, forkPath.toString());
        JsonNode f1 = Json.treeOrNull(fork1), f2 = Json.treeOrNull(fork2);
        String forkId = f1 == null ? "" : f1.path("docId").asText("");
        String origDocIdAfter = "";
        try (ZipFile zip = new ZipFile(copyA.toFile())) { origDocIdAfter = Json.tree(new String(zip.getInputStream(zip.getEntry("document.json")).readAllBytes(), StandardCharsets.UTF_8)).path("docId").asText(""); }
        check("另存为到新文件：分叉出独立文件标识（与当前标签及副本均不同），再次保存标识稳定，原文件标识不受影响", f1 != null && f1.path("ok").asBoolean(false) && f2 != null && f2.path("ok").asBoolean(false) && !forkId.isEmpty() && !forkId.equals(idA) && !forkId.equals(idB) && forkId.equals(f2.path("docId").asText("")) && idA != null && idA.equals(origDocIdAfter), "fork=" + forkId + " origAfter=" + origDocIdAfter + " ref=" + ref + " forkRes=" + fork1);
        forceCloseActive(); forceCloseActive();
        Thread.sleep(300);
        // 关闭全部标签后单独打开副本：持久归属标记仍然生效，副本继续使用自己的独立标识（跨重启不与原稿串用草稿/历史）
        boolean reopenB = openProjectWait(copyB);
        String idB2 = activeId();
        check("关闭原稿后单独打开副本：仍按持久归属标记得到独立文档 ID（重启后也不与原稿串用草稿/历史）", reopenB && idB != null && idB.equals(idB2) && !idB.equals(idA) && idB.startsWith("copy-"), "idB=" + idB + " reopen=" + idB2);
        forceCloseActive();
        Thread.sleep(300);
        Files.deleteIfExists(slimPath); Files.deleteIfExists(copyA); Files.deleteIfExists(copyB); Files.deleteIfExists(forkPath);
        try (var st = Files.walk(pk)) { st.sorted(java.util.Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) { } }); }

        // ---------- 6) 图片任务票据：回调绑定文档/目标/票据 + 重复与错配结果无效 + 远端批处理（P0-04 / P1-05） ----------
        app.js("G.App.newBlankDoc()"); Thread.sleep(250); String pA = activeId();
        app.js("(function(){var d=G.App.active();d.title='图片文档A';d.chapters[0].kids[0].text='A文';G.Render.renderAll(d);G.Model.changed(d,'structure');})()");
        app.js("G.App.newBlankDoc()"); Thread.sleep(250); String pB = activeId();
        app.js("(function(){var d=G.App.active();d.title='图片文档B';d.chapters[0].kids[0].text='B文';G.Render.renderAll(d);G.Model.changed(d,'structure');})()");
        String imgData1 = makeDataUrl(140, 90, "png", new Color(26, 127, 90), new Color(180, 230, 120), "给A的图");
        String cb1 = app.js("(function(){var A=G.App.docs.filter(function(d){return d.id===" + GenesisApp.jsStr(pA) + ";})[0];" +
                "G.App.activateDoc(A.id);var h=window.__host;var ticket=null;" +
                "window.__host={requestInsertImages:function(id,t,job){ticket={id:id,t:t,job:job};return true;}};" +
                "try{G.Images.requestInsert(A,null);}finally{window.__host=h;}" +
                "window.__cb={A:A,ticket:ticket};" +
                "return JSON.stringify({reqDoc:ticket?ticket.id:'',reqTarget:ticket?ticket.t:'',reqJob:ticket?ticket.job:'',jobs:A.imageJobs.size});})()");
        JsonNode cbj1 = Json.treeOrNull(cb1);
        check("发起插图请求：宿主收到 docId / 目标位置 / 任务票据 job，文档记录在途图片任务", cbj1 != null && pA != null && pA.equals(cbj1.path("reqDoc").asText()) && cbj1.path("reqJob").asText().startsWith("img") && cbj1.path("jobs").asInt() == 1, cb1);
        String cb2 = app.js("(function(){var A=window.__cb.A,t=window.__cb.ticket;G.App.activateDoc(" + GenesisApp.jsStr(pB) + ");" +
                "var meta=window.__host.addAssetFromDataUrl(A.id," + GenesisApp.jsStr(imgData1) + ",'给A的图.png');var arr=JSON.stringify([JSON.parse(meta)]);" +
                // 错误 job、错误 target 的回执必须无效
                "window.__genesisAPI.onImagesChosen(A.id,'addPic',arr,'','img-wrong');" +
                "window.__genesisAPI.onImagesChosen(A.id,'addPic',arr,'n-wrong',t.job);" +
                "var ignored={photos:A.photos.length,jobs:A.imageJobs.size};" +
                "window.__genesisAPI.onImagesChosen(A.id,'addPic',arr,t.t,t.job);" +
                "var once={photos:A.photos.length,jobs:A.imageJobs.size,active:G.App.activeId,Bphotos:G.App.docs.filter(function(d){return d.id===" + GenesisApp.jsStr(pB) + ";})[0].photos.length,paperImgs:document.querySelectorAll('#paper img').length};" +
                // 重复回执必须无效
                "window.__genesisAPI.onImagesChosen(A.id,'addPic',arr,t.t,t.job);" +
                "var twice={photos:A.photos.length,jobs:A.imageJobs.size};" +
                "return JSON.stringify({ignored:ignored,once:once,twice:twice});})()");
        JsonNode cbj2 = Json.treeOrNull(cb2);
        boolean imgRouteOk = cbj2 != null && cbj2.path("ignored").path("photos").asInt() == 0 && cbj2.path("ignored").path("jobs").asInt() == 1
                && cbj2.path("once").path("photos").asInt() == 1 && cbj2.path("once").path("jobs").asInt() == 0 && pB != null && pB.equals(cbj2.path("once").path("active").asText()) && cbj2.path("once").path("Bphotos").asInt() == 0 && cbj2.path("once").path("paperImgs").asInt() == 0
                && cbj2.path("twice").path("photos").asInt() == 1 && cbj2.path("twice").path("jobs").asInt() == 0;
        check("图片异步回调按票据校验：A 请求插图后切到 B，图片仍只插入 A 一次；错误 job / 目标位置不符 / 重复的回执一律无效，B 不受影响", imgRouteOk, cb2);
        app.js("delete window.__cb");
        app.js("G.App.activateDoc(" + GenesisApp.jsStr(pA) + ")");
        Thread.sleep(800);
        check("切回 A 后新插入的图片正常显示", "1".equals(app.js("(function(){var d=G.App.active();var im=document.querySelectorAll('#paper img');return (d.id===" + GenesisApp.jsStr(pA) + " && im.length===1 && im[0].complete && im[0].naturalWidth>0 && d.photos.filter(function(p){return G.Render.isMissingImg(d,p);}).length===0)?'1':'0';})()")));
        String r1 = makeDataUrl(100, 70, "png", new Color(24, 91, 212), new Color(160, 200, 250), "remote1");
        String r2 = makeDataUrl(100, 70, "png", new Color(180, 62, 53), new Color(250, 190, 140), "remote2");
        String rb = app.js("(function(){var d=G.App.active();" +
                "var nodes=[];for(var i=0;i<3;i++){var n={id:G.Model.newNodeId(d,'n'),style:'display:block;width:100%;',missing:true,remoteSrc:'https://example.invalid/r'+i+'.jpg',missingName:'r'+i+'.jpg'};d.chapters[0].kids.push(n);nodes.push(n.id);}G.Model.index(d);" +
                "G.Render.renderAll(d);G.Model.changed(d,'structure');var before=d.before.length;" +
                "var h=window.__host;var rt=null;" +
                "window.__host={downloadRemoteImages:function(docId,list,job){rt={docId:docId,list:JSON.parse(list),job:job};return true;}};" +
                "try{G.Bridge.downloadRemoteImages(d.id,JSON.stringify(nodes.map(function(id,i){return {nodeId:id,src:'https://example.invalid/r'+i+'.jpg'};})));}finally{window.__host=h;}" +
                "var origRA=G.Render.renderAll;var count=0;G.Render.renderAll=function(){count++;return origRA.apply(this,arguments);};" +
                "var metas=[" + GenesisApp.jsStr(r1) + "," + GenesisApp.jsStr(r2) + "].map(function(u,i){return JSON.parse(window.__host.addAssetFromDataUrl(d.id,u,'r'+i+'.png'));});" +
                "var call=window.__genesisAPI.onRemoteImage;var bad={};" +
                "call(d.id,nodes[0],JSON.stringify({ok:true,meta:metas[0]}),'img-wrong','https://example.invalid/r0.jpg');" +
                "call(d.id,nodes[0],JSON.stringify({ok:true,meta:metas[0]}),rt.job,'https://example.invalid/old-url.jpg');" +
                "bad.missing=d.photos.filter(function(p){return G.Render.isMissingImg(d,p);}).length;bad.ra=count;" +
                "call(d.id,nodes[0],JSON.stringify({ok:true,meta:metas[0]}),rt.job,'https://example.invalid/r0.jpg');" +
                // 重复回执（节点 remoteSrc 已被替换）必须无效
                "call(d.id,nodes[0],JSON.stringify({ok:true,meta:metas[0]}),rt.job,'https://example.invalid/r0.jpg');" +
                "call(d.id,nodes[1],JSON.stringify({ok:true,meta:metas[1]}),rt.job,'https://example.invalid/r1.jpg');" +
                "call(d.id,nodes[2],JSON.stringify({ok:false,error:'模拟失败'}),rt.job,'https://example.invalid/r2.jpg');" +
                "var mid={missing:d.photos.filter(function(p){return G.Render.isMissingImg(d,p);}).length,ra:count,imgs:document.querySelectorAll('#paper img').length,steps:d.before.length-before,pending:d.imageJobs.size};" +
                "G.Images.onRemoteDone(d,2,1);" +
                "var after={missing:d.photos.filter(function(p){return G.Render.isMissingImg(d,p);}).length,ra:count,imgs:document.querySelectorAll('#paper img').length,steps:d.before.length-before};" +
                "G.Render.renderAll=origRA;" +
                "window.__genesisAPI.onImageEnd(d.id,rt.job);var jobsAfter=G.App.active().imageJobs.size;" +
                "return JSON.stringify({bad:bad,mid:mid,after:after,jobsAfter:jobsAfter});})()");
        JsonNode rbj = Json.treeOrNull(rb);
        boolean remoteBatchOk = rbj != null && rbj.path("bad").path("missing").asInt() == 3 && rbj.path("bad").path("ra").asInt() == 0
                && rbj.path("mid").path("missing").asInt() == 1 && rbj.path("mid").path("ra").asInt() == 0 && rbj.path("mid").path("imgs").asInt() == 3 && rbj.path("mid").path("pending").asInt() == 1
                && rbj.path("after").path("missing").asInt() == 1 && rbj.path("after").path("ra").asInt() == 1 && rbj.path("after").path("imgs").asInt() == 3 && rbj.path("after").path("steps").asInt() == 1
                && rbj.path("jobsAfter").asInt() == 0;
        check("远程图片批量下载：票据/来源地址不匹配与重复回执无效；逐张只局部替换对应图片，整批仅重绘 1 次、仅记 1 条撤销快照（失败项保留占位）", remoteBatchOk, rb);
        String rundo = eval("(function(){var d=G.App.active();G.Model.undo(d);return d.photos.filter(function(p){return G.Render.isMissingImg(d,p);}).length;})()");
        check("远程图片批处理可一步撤销（撤销后 3 张远程图片全部恢复为占位）", rundo != null && rundo.trim().equals("3"), "missingAfterUndo=" + rundo);
        app.js("G.Model.redo(G.App.active())"); Thread.sleep(250);
        forceCloseActive(); forceCloseActive(); Thread.sleep(300);

        // ---------- 7) 源代码模式保护：单一状态 / 三选一续接弹窗 / 源码内 Ctrl+S 只处理一次（P0-05） ----------
        app.js("G.App.newBlankDoc()"); Thread.sleep(250); String sA = activeId();
        app.js("(function(){var d=G.App.active();d.title='源码文档A';d.chapters[0].kids[0].text='源码原始内容';G.Render.renderAll(d);G.Model.changed(d,'structure');})()");
        app.js("G.App.newBlankDoc()"); Thread.sleep(250); String sB = activeId();
        Path srcSave = work.resolve("源码快捷键.geditor");
        Files.deleteIfExists(srcSave);
        GenesisApp.projects.setFilePathForTest(sA, srcSave.toString());
        app.js("G.App.activateDoc(" + GenesisApp.jsStr(sA) + ");G.Source.open()");
        Thread.sleep(700);
        JsonNode sOpen = evalTree("({appOn:G.App.sourceOn,isOpen:G.Source.isOpen(),docId:G.Source.docId(),btn:document.getElementById('btnSource').classList.contains('active')})");
        check("打开源代码模式后 App.sourceOn 与源码状态同步（单一状态来源）", sOpen != null && sOpen.path("appOn").asBoolean() && sOpen.path("isOpen").asBoolean() && sA != null && sA.equals(sOpen.path("docId").asText()) && sOpen.path("btn").asBoolean(), String.valueOf(sOpen));
        app.js("(function(){var ta=document.getElementById('srcArea');ta.value=ta.value.replace('源码原始内容','源码已修改未应用');ta.dispatchEvent(new Event('input',{bubbles:true}));})()");
        Thread.sleep(450);
        // 7.1 切标签：弹三选一；选「继续编辑」→ 不切换，源码保持打开
        app.js("G.App.activateDoc(" + GenesisApp.jsStr(sB) + ")"); Thread.sleep(450);
        JsonNode sp = evalTree("({modal:G.util.isModalOpen(),btns:Array.from(document.querySelectorAll('#modalRoot .modal-foot .btn')).map(function(b){return b.textContent.trim();}),active:G.App.activeId,srcOpen:G.Source.isOpen()})");
        boolean srcPromptOk = sp != null && sp.path("modal").asBoolean() && sA != null && sA.equals(sp.path("active").asText()) && sp.path("srcOpen").asBoolean();
        if (sp != null) { String all = sp.path("btns").toString(); srcPromptOk = srcPromptOk && all.contains("继续编辑") && all.contains("放弃修改") && all.contains("应用修改"); }
        check("源代码有未应用修改时切换文章：弹出「继续编辑 / 放弃修改 / 应用修改」三选一，未选择前不切换", srcPromptOk, String.valueOf(sp));
        clickModalButton("继续编辑"); Thread.sleep(400);
        check("选择「继续编辑」后保持原文章与源码修改", "1".equals(app.js("(G.App.activeId===" + GenesisApp.jsStr(sA) + " && G.Source.isOpen() && G.Source.isDirty() && !G.util.isModalOpen())?'1':'0'")));
        // 7.2 新建 / 导出：同样先弹窗，选继续编辑后不新建、不打开导出
        app.js("window.__docCount=G.App.docs.length;G.App.newBlankDoc()"); Thread.sleep(400);
        clickModalButton("继续编辑"); Thread.sleep(350);
        check("源代码未应用时新建文章：先弹窗询问，选择「继续编辑」后不新建", "1".equals(app.js("(G.App.docs.length===window.__docCount && G.App.activeId===" + GenesisApp.jsStr(sA) + ")?'1':'0'")));
        app.js("G.ExportUI.open()"); Thread.sleep(400);
        clickModalButton("继续编辑"); Thread.sleep(350);
        check("源代码未应用时打开导出对话框：先弹窗询问，选择「继续编辑」后不打开导出", "1".equals(app.js("(!document.querySelector('#exportOpts') && G.Source.isOpen())?'1':'0'")));
        // 7.3 关闭所属文章：选择继续编辑后不关闭
        app.js("G.App.closeDoc(" + GenesisApp.jsStr(sA) + ")"); Thread.sleep(400);
        clickModalButton("继续编辑"); Thread.sleep(350);
        check("源代码未应用时关闭所属文章：先弹窗询问，选择「继续编辑」后不关闭", "1".equals(app.js("(G.App.docs.some(function(d){return d.id===" + GenesisApp.jsStr(sA) + ";}) && G.Source.isOpen())?'1':'0'")));
        // 7.4 源码框内 Ctrl+S：只处理一次——先应用源码再保存工程，不残留二次弹窗
        app.js("(function(){var ta=document.getElementById('srcArea');ta.dispatchEvent(new KeyboardEvent('keydown',{bubbles:true,cancelable:true,key:'s',code:'KeyS',ctrlKey:true}));})()");
        boolean srcSaved = waitJs("!G.Source.isOpen() && G.App.active().id===" + GenesisApp.jsStr(sA) + " && !G.App.active().dirty", 12000);
        Thread.sleep(300);
        String savedText = "";
        if (Files.exists(srcSave)) { try (ZipFile zip = new ZipFile(srcSave.toFile())) { savedText = new String(zip.getInputStream(zip.getEntry("document.json")).readAllBytes(), StandardCharsets.UTF_8); } }
        check("源码框内按 Ctrl+S 只处理一次：应用源码并直接保存工程，不出现第二次询问弹窗", srcSaved && !"1".equals(app.js("G.util.isModalOpen()?'1':'0'")) && savedText.contains("源码已修改未应用"), "saved=" + srcSaved + " modal=" + app.js("G.util.isModalOpen()?'1':'0'") + " hasText=" + savedText.contains("源码已修改未应用"));
        JsonNode sApplied = evalTree("({open:G.Source.isOpen(),appOn:G.App.sourceOn,text:G.Render.plainText(G.App.active())})");
        check("应用源代码后关闭源码视图、状态复位，修改写入所属文档", sApplied != null && !sApplied.path("open").asBoolean() && !sApplied.path("appOn").asBoolean() && sApplied.path("text").asText().contains("源码已修改未应用"), String.valueOf(sApplied));
        // 7.5 弹窗选择「应用修改」后自动继续原操作（切到 B）
        app.js("G.Source.open()"); Thread.sleep(600);
        app.js("(function(){var ta=document.getElementById('srcArea');ta.value=ta.value.replace('源码已修改未应用','源码应用后切换');ta.dispatchEvent(new Event('input',{bubbles:true}));})()");
        Thread.sleep(300);
        app.js("G.App.activateDoc(" + GenesisApp.jsStr(sB) + ")"); Thread.sleep(450);
        clickModalButton("应用修改");
        boolean switched = waitJs("G.App.activeId===" + GenesisApp.jsStr(sB) + " && !G.Source.isOpen()", 5000);
        String textA = app.js("(function(){var d=G.App.docs.filter(function(x){return x.id===" + GenesisApp.jsStr(sA) + ";})[0];return d?G.Render.plainText(d):'';})()");
        check("弹窗选择「应用修改」：修改应用到 A 并自动继续切换到 B（源码视图关闭）", switched && textA != null && textA.contains("源码应用后切换") && "1".equals(app.js("(G.App.docs.filter(function(x){return x.id===" + GenesisApp.jsStr(sA) + ";})[0].dirty)?'1':'0'")), "textA=" + (textA == null ? "null" : textA.substring(0, Math.min(80, textA.length()))));
        // 7.6 弹窗选择「放弃修改」后自动继续（从 A 切到 B，且 A 内容不变）
        app.js("G.App.activateDoc(" + GenesisApp.jsStr(sA) + ")"); Thread.sleep(400);
        app.js("G.Source.open()"); Thread.sleep(600);
        app.js("(function(){var ta=document.getElementById('srcArea');ta.value=ta.value.replace('源码应用后切换','这段源码将被放弃');ta.dispatchEvent(new Event('input',{bubbles:true}));})()");
        Thread.sleep(300);
        app.js("G.App.activateDoc(" + GenesisApp.jsStr(sB) + ")"); Thread.sleep(450);
        clickModalButton("放弃修改");
        boolean switched2 = waitJs("G.App.activeId===" + GenesisApp.jsStr(sB) + " && !G.Source.isOpen()", 5000);
        String textA2 = app.js("(function(){var d=G.App.docs.filter(function(x){return x.id===" + GenesisApp.jsStr(sA) + ";})[0];return d?G.Render.plainText(d):'';})()");
        check("弹窗选择「放弃修改」：源码修改被丢弃（A 内容不变）并自动继续切换到 B", switched2 && textA2 != null && textA2.contains("源码应用后切换") && !textA2.contains("这段源码将被放弃"), textA2 == null ? "null" : textA2.substring(0, Math.min(80, textA2.length())));
        // 7.7 编辑器内「取消」按钮：确认放弃后关闭源码视图
        app.js("G.App.activateDoc(" + GenesisApp.jsStr(sA) + ")"); Thread.sleep(400);
        app.js("G.Source.open()"); Thread.sleep(600);
        app.js("(function(){var ta=document.getElementById('srcArea');ta.value=ta.value+'<!-- x -->';ta.dispatchEvent(new Event('input',{bubbles:true}));})()");
        Thread.sleep(300);
        app.js("document.getElementById('srcCancel').click()"); Thread.sleep(450);
        clickModalButton("放弃修改"); Thread.sleep(450);
        check("取消源代码模式（确认放弃）后状态复位", "1".equals(app.js("(function(){return (!G.Source.isOpen() && !G.App.sourceOn && document.getElementById('sourceView').hidden)?'1':'0';})()")));
        forceCloseActive(); forceCloseActive(); Thread.sleep(250);
        Files.deleteIfExists(srcSave);

        // ---------- 8) 退出流程：「保留草稿并退出」/「放弃修改并退出」（P0-02 JS 流程） ----------
        app.js("G.App.newBlankDoc()"); Thread.sleep(250);
        String eDoc = activeId();
        String exitDataUrl = makeDataUrl(220, 140, "png", new Color(24, 91, 212), new Color(255, 200, 90), "退出草稿图");
        app.js("(function(){var d=G.App.active();d.title='保留草稿测试文章';var m=JSON.parse(window.__host.addAssetFromDataUrl(d.id," + GenesisApp.jsStr(exitDataUrl) + ",'exit.png'));G.Images.insertImageNodes(d,[m],null);var n=null;d.nodes.forEach(function(x){if(G.isText(x)&&!n)n=x;});G.Edit.focusLeaf(d,n,0,0);document.execCommand('insertText',false,'退出前最后一段草稿文字');G.Chrome.updateTitle();})()");
        Thread.sleep(300);
        app.js("(function(){window.__exitKeep=null;window.__origConfirmExit=G.Bridge.confirmExit;G.Bridge.confirmExit=function(k){window.__exitKeep=k;};})()");
        app.js("window.__genesisAPI.requestClose()"); Thread.sleep(500);
        clickModalButton("保留草稿并退出");
        boolean flushed = false;
        for (int i = 0; i < 120; i++) { if ("1".equals(app.js("(window.__exitKeep===true)?'1':'0'"))) { flushed = true; break; } Thread.sleep(100); }
        Path draftFile = GenesisApp.paths.draftsDir.resolve(eDoc).resolve("draft.json");
        String draftText = Files.exists(draftFile) ? Files.readString(draftFile, StandardCharsets.UTF_8) : "";
        long draftAssets = Files.isDirectory(draftFile.getParent().resolve("assets")) ? Files.list(draftFile.getParent().resolve("assets")).count() : 0;
        check("退出对话框「保留草稿并退出」：先立即写入最新草稿（文字+图片）完成后再通知宿主保留草稿退出", flushed && draftText.contains("退出前最后一段草稿文字") && draftText.contains("exit.png") && draftAssets >= 1, "keep=" + app.js("String(window.__exitKeep)") + " draft=" + Files.exists(draftFile) + " assets=" + draftAssets);
        app.js("G.Bridge.confirmExit=window.__origConfirmExit;");
        app.js("(function(){window.__exitKeep=null;window.__origConfirmExit=G.Bridge.confirmExit;G.Bridge.confirmExit=function(k){window.__exitKeep=k;};window.__genesisAPI.requestClose();})()");
        Thread.sleep(500);
        clickModalButton("放弃修改并退出"); Thread.sleep(500);
        clickModalButton("确认放弃"); Thread.sleep(500);
        check("退出对话框「放弃修改并退出」：二次确认后传入 keepDrafts=false（宿主清理草稿）", "1".equals(app.js("(window.__exitKeep===false)?'1':'0'")));
        app.js("G.Bridge.confirmExit=window.__origConfirmExit;");
        forceCloseActive(); Thread.sleep(200);

        // ---------- 8b) 无效草稿拒写（P1-02 防护） ----------
        app.js("G.App.newBlankDoc()"); Thread.sleep(250);
        String badDoc = activeId();
        app.js("(function(){var d=G.App.active();if(d._autosaveTimer){clearTimeout(d._autosaveTimer);d._autosaveTimer=null;}})()");
        app.js("window.__host.autosave(" + GenesisApp.jsStr(badDoc) + ",'{\"docId\":\"" + badDoc + "\",\"chapters\":\"oops\"}','{}','w-bad')");
        Thread.sleep(700);
        Path badDraft = GenesisApp.paths.draftsDir.resolve(badDoc).resolve("draft.json");
        check("宿主拒绝写入无效草稿（缺少 chapters 的损坏内容不会生成/覆盖草稿文件）", !Files.exists(badDraft), badDraft.toString());
        forceCloseActive(); Thread.sleep(200);

        // ---------- 9) 长图分卷 / 缺图报错（P0-06） ----------
        app.js("G.App.newBlankDoc()"); Thread.sleep(250);
        String tDoc = activeId();
        app.js("(function(){var d=G.App.active();d.title='超长文章分卷测试';function mk(){return G.Model.newNodeId(d,'n');}var kids=[];var style='margin:0 0 18px;font-size:16px;line-height:1.8;color:#1d1d1f;';var sent='这是一段用于测试超长文章长图分卷导出的正文内容，确保每一卷都完整覆盖文章的全部段落而不被截断。';for(var i=0;i<260;i++){kids.push({id:mk(),tag:'p',style:style,text:'第'+(i+1)+'段：'+sent+sent+sent});}d.chapters[0].kids=kids;G.Render.renderAll(d);G.Model.changed(d,'structure');})()");
        Thread.sleep(500);
        Path volDir = work.resolve("vol");
        Files.createDirectories(volDir);
        Path volTarget = volDir.resolve("超长文章_长图.png");
        String volRes = GenesisApp.exports.exportLongImageTo(tDoc, Json.write(Json.obj("format", "png", "imgWidth", 750, "scale", 2, "quality", 0.9, "fileName", "超长文章_长图")), volTarget);
        JsonNode vr = Json.treeOrNull(volRes);
        File[] volFiles = volDir.toFile().listFiles((dir, n) -> n.startsWith("超长文章_长图") && n.endsWith(".png"));
        int totalVolH = 0, volCount = volFiles == null ? 0 : volFiles.length;
        boolean allOk = volCount >= 2;
        int lastVolBottomInk = 0;
        if (volFiles != null && volFiles.length > 0) {
            java.util.Arrays.sort(volFiles, java.util.Comparator.comparing(File::getName));
            for (File vf : volFiles) {
                BufferedImage im = ImageIO.read(vf);
                if (im == null || im.getWidth() != 1500 || im.getHeight() > 60000) { allOk = false; continue; }
                totalVolH += im.getHeight();
            }
            BufferedImage last = ImageIO.read(volFiles[volFiles.length - 1]);
            if (last != null) {
                int y0 = Math.max(0, last.getHeight() - 260), y1 = last.getHeight() - 20;
                for (int y = y0; y < y1 && y < last.getHeight(); y += 2) for (int x = 80; x < last.getWidth() - 80 && x < last.getWidth(); x += 4) { int rgb = last.getRGB(x, y); int r = (rgb >> 16) & 255, g2 = (rgb >> 8) & 255, b2 = rgb & 255; if (r < 200 || g2 < 200 || b2 < 200) lastVolBottomInk++; }
            }
        }
        check("超长文章导出长图：自动拆分为多张连续 PNG（不再截断），每张宽 1500px 且高度不超限", vr != null && vr.path("ok").asBoolean(false) && volCount >= 2 && allOk && totalVolH > 60000, "volumes=" + volCount + " totalHpx=" + totalVolH + " result=" + (volRes == null ? "" : volRes.substring(0, Math.min(240, volRes.length()))));
        check("长图分卷完整性：最后一卷底部仍有正文内容（结尾未被截断）", lastVolBottomInk > 20, "bottomInk=" + lastVolBottomInk);
        // 缺图/损坏图片：新增一张图片节点（不在主界面渲染，避免 WebKit 缓存命中原图），
        // 随即把宿主资源字节破坏为无效数据（元数据仍存在），导出时应检测到加载失败并中止
        JsonNode extra = Json.treeOrNull(app.js("(function(){var d=G.App.active();var m=JSON.parse(window.__host.addAssetFromDataUrl(d.id," + GenesisApp.jsStr(makeDataUrl(180, 100, "png", new Color(24, 91, 212), new Color(160, 200, 250), "broken")) + ",'broken.png'));G.Images.addAsset(d,m);var ph={id:G.Model.newNodeId(d,'n'),style:'display:block;width:100%;height:120px;',pic:m.id};d.chapters[0].kids.push(ph);G.Model.index(d);G.Model.changed(d,'structure');return JSON.stringify({id:m.id});})()"));
        String broken = extra == null ? "" : extra.path("id").asText("");
        String brk = app.js("String(window.__host.testBreakAsset(" + GenesisApp.jsStr(tDoc) + "," + GenesisApp.jsStr(broken) + "))");
        Log.info("[selftest] testBreakAsset => " + brk + " broken=" + broken);
        Path ghostOut = volDir.resolve("broken.png");
        String brokenRes = GenesisApp.exports.exportLongImageTo(tDoc, Json.write(Json.obj("format", "png", "imgWidth", 750, "scale", 2, "quality", 0.9)), ghostOut);
        JsonNode br = Json.treeOrNull(brokenRes);
        check("导出时图片加载失败会明确报错并中止（不生成缺图/不完整的文件）", "OK".equals(brk) && br != null && !br.path("ok").asBoolean(true) && br.path("error").asText().contains("图片") && !Files.exists(ghostOut), "break=" + brk + " " + brokenRes);
        forceCloseActive();
        try (var st = Files.walk(volDir)) { st.sorted(java.util.Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) { } }); }
    }

    /** 两进程测试（一）：构造未保存文章 → 写入草稿 → 以「保留草稿并退出」方式正常退出（run() 末尾调用 confirmExit(true)）。 */
    private void stageDraftExit() throws Exception {
        app.js("G.App.newBlankDoc()"); Thread.sleep(300);
        String docId = activeId();
        String du = makeDataUrl(200, 130, "png", new Color(24, 91, 212), new Color(255, 200, 90), "保留草稿退出");
        app.js("(function(){var d=G.App.active();d.title='保留草稿并退出的文章';var m=JSON.parse(window.__host.addAssetFromDataUrl(d.id," + GenesisApp.jsStr(du) + ",'draft-exit.png'));G.Images.insertImageNodes(d,[m],null);var n=null;d.nodes.forEach(function(x){if(G.isText(x)&&!n)n=x;});G.Edit.focusLeaf(d,n,0,0);document.execCommand('insertText',false,'保留草稿退出的正文');G.Chrome.updateTitle();})()");
        Thread.sleep(300);
        app.js("G.App.runAutosave(G.App.active())");
        Path df = GenesisApp.paths.draftsDir.resolve(docId).resolve("draft.json");
        boolean okDraft = false;
        for (int i = 0; i < 100; i++) { if (Files.exists(df) && Files.readString(df, StandardCharsets.UTF_8).contains("保留草稿退出的正文")) { okDraft = true; break; } Thread.sleep(100); }
        Thread.sleep(300);
        check("准备：未保存文章已写入草稿（含图片）", okDraft, df.toString());
    }

    /** 两进程测试（二）：新进程启动后应自动恢复「保留草稿并退出」的文章（文字 + 图片，dirty 未保存状态）。 */
    private void stageDraftExitRecover() throws Exception {
        GenesisApp.projects.startup(new ArrayList<>());
        boolean rec = waitJs("G.App.docs.length>=1 && G.App.active() && G.Render.plainText(G.App.active()).indexOf('保留草稿退出的正文')>=0", 12000);
        Thread.sleep(1500);
        JsonNode st = evalTree("(function(){var d=G.App.active();if(!d)return null;var imgs=Array.from(document.querySelectorAll('#paper img'));return {title:d.title,photos:d.photos.length,loaded:imgs.filter(function(i){return i.complete&&i.naturalWidth>0;}).length,missing:d.photos.filter(function(p){return G.Render.isMissingImg(d,p);}).length,dirty:d.dirty,text:G.Render.plainText(d)};})()");
        check("「保留草稿并退出」后重新启动：自动恢复未保存的文章（文字 + 图片，保持未保存状态）", rec && st != null && st.path("text").asText().contains("保留草稿退出的正文") && st.path("photos").asInt() == 1 && st.path("loaded").asInt() == 1 && st.path("missing").asInt() == 0 && st.path("dirty").asBoolean(), st == null ? "null" : st.toString());
        shot("reliability-draft-restored");
    }

    public int run() {
        int code = 0;
        String stage = env("GENESIS_SELFTEST_STAGE");
        if (stage == null || stage.isBlank()) stage = "p0";
        try {
            Files.createDirectories(outDir);
            report.put("startedAt", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()));
            report.put("stage", stage);
            report.put("dataDir", GenesisApp.paths.dataDir.toString());
            report.put("version", GenesisApp.VERSION);
            Thread.sleep(800);
            boolean ready = waitJs("window.__genesisAPI && G.App && G.App.docs", 15000);
            String bootErrors = app.js("JSON.stringify(window.__bootErrors||[])");
            step("界面启动完成且无脚本错误", ready && (bootErrors == null || "[]".equals(bootErrors)), bootErrors);
            if ("p0".equals(stage)) stageP0();
            else if ("p1".equals(stage)) stageP1();
            else if ("p2".equals(stage)) stageP2();
            else if ("crash".equals(stage)) stageCrash();
            else if ("crash-recover".equals(stage)) stageCrashRecover();
            else if ("session-a".equals(stage)) stageSessionA();
            else if ("session-b".equals(stage)) stageSessionB();
            else if ("perf".equals(stage)) stagePerf();
            else if ("ui".equals(stage)) stageUi();
            else if ("kbd".equals(stage)) stageKbd();
            else if ("robot".equals(stage)) stageRobot();
            else if ("welcome".equals(stage)) stageWelcome();
            else if ("update".equals(stage)) stageUpdate();
            else if ("reliability".equals(stage)) stageReliability();
            else if ("draft-exit".equals(stage)) stageDraftExit();
            else if ("draft-exit-recover".equals(stage)) stageDraftExitRecover();
            else if ("reopen".equals(stage)) stageReopen();
            else step("未知阶段 " + stage, false);
        } catch (Throwable e) {
            Log.error("[selftest] 异常", e);
            report.put("error", String.valueOf(e));
            try { shot("error-state"); } catch (Throwable ignored) { }
            code = 1;
        }
        report.set("steps", steps);
        report.put("failCount", failCount);
        report.put("ok", failCount == 0 && code == 0);
        report.put("finishedAt", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()));
        try {
            Files.writeString(outDir.resolve("selftest-report.json"), Json.pretty(report), StandardCharsets.UTF_8);
        } catch (Exception e) { Log.error("写自检报告失败", e); }
        if ("crash".equals(stage)) {
            // 模拟异常崩溃：跳过正常退出清理，强制终止进程
            Log.info("[selftest] 模拟崩溃：强制终止进程（不执行退出清理）");
            Runtime.getRuntime().halt(0);
        }
        if ("session-a".equals(stage)) {
            // 正常退出：走与用户关闭窗口相同的清理与确认流程
            Log.info("[selftest] 正常退出并写入会话记录");
            GenesisApp.INSTANCE.confirmExit();
            try { Thread.sleep(6000); } catch (InterruptedException ignored) { }
            return code;
        }
        if ("draft-exit".equals(stage)) {
            // 以「保留草稿并退出」方式正常退出：保留草稿与会话记录，供下一进程验证自动恢复
            Log.info("[selftest] 以保留草稿并退出方式正常退出");
            GenesisApp.INSTANCE.confirmExit(true);
            try { Thread.sleep(6000); } catch (InterruptedException ignored) { }
            return code;
        }
        return code != 0 ? code : (failCount > 0 ? 1 : 0);
    }
}
