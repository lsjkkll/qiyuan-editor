package cn.genesis.editor.service;

import cn.genesis.editor.GenesisApp;
import cn.genesis.editor.util.Json;
import cn.genesis.editor.util.Log;
import com.fasterxml.jackson.databind.node.ObjectNode;
import javafx.concurrent.Worker;
import javafx.embed.swing.SwingFXUtils;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.transform.Scale;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 长图 / PDF 导出渲染器：使用一个离屏隐藏 WebView 加载 export.html，按视口高度分段滚动截图后拼接成整张图。
 * 所有 WebView 操作都在 JavaFX 线程执行；调用方应在后台线程调用本类方法。
 *
 * 完整性保证：
 *  - 等待所有图片加载结束（成功或失败）后才继续；若有图片加载失败或 30 秒内未完成，直接报错中止，不生成缺图/截断的文件；
 *  - 超出单张图像尺寸上限（编码器单边约 65500px / 像素总量上限）的超长文章按卷拆分输出多张连续长图（第 1 卷、第 2 卷…），不再截断内容。
 */
public final class ExportRenderer {
    private static final double MAX_PIXELS = 90_000_000.0;
    private static final int VIEWPORT_CSS = 1400;
    /** JPEG 编码器单边最大 65500px，取 60000 留出余量 */
    private static final int MAX_VOLUME_OUT_PX = 60_000;
    /** 文档 CSS 高度上限（约 40 万像素），超过则明确报错而不是静默截断 */
    private static final int MAX_DOC_CSS_HEIGHT = 400_000;
    private Stage stage;
    private WebView web;

    private void ensureCreated() {
        CountDownLatch loaded = new CountDownLatch(1);
        GenesisApp.fx(() -> {
            if (web != null) { loaded.countDown(); return null; }
            web = new WebView();
            web.setContextMenuEnabled(false);
            WebEngine eng = web.getEngine();
            eng.setJavaScriptEnabled(true);
            eng.getLoadWorker().stateProperty().addListener((o, ov, nv) -> {
                if (nv == Worker.State.SUCCEEDED || nv == Worker.State.FAILED) loaded.countDown();
            });
            Pane root = new Pane(web);
            Scene sc = new Scene(root, 750, 600);
            stage = new Stage();
            stage.initStyle(StageStyle.UNDECORATED);
            try { stage.initOwner(GenesisApp.INSTANCE.stage); } catch (Exception ignored) { }
            stage.setScene(sc);
            stage.setX(0); stage.setY(0);
            eng.load("genesis://app/export.html");
            return null;
        });
        try {
            if (!loaded.await(20, TimeUnit.SECONDS)) throw new RuntimeException("导出渲染页加载超时");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
        long deadline = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < deadline) {
            Boolean ok = GenesisApp.fx(() -> Boolean.TRUE.equals(web.getEngine().executeScript("typeof window.__expRender === 'function'")));
            if (Boolean.TRUE.equals(ok)) return;
            sleep(60);
        }
        throw new RuntimeException("导出渲染页未就绪");
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    /**
     * 渲染整篇为一张或多张连续图像（超长时自动分卷）。format: png | jpg。
     * 返回值至少 1 张；多于 1 张表示按卷拆分。所有卷都成功生成后才返回，任何缺图/加载超时都会抛出异常。
     */
    public List<byte[]> renderVolumes(String docJson, String css, String docId, int widthCss, double scale, String format, double quality) throws Exception {
        try {
            ensureCreated();
            ObjectNode payload = Json.obj();
            payload.put("docId", docId);
            payload.put("css", css == null ? "" : css);
            payload.put("width", widthCss);
            payload.set("doc", Json.tree(docJson));
            DocSession sess = GenesisApp.registry.get(docId);
            if (sess != null) {
                ObjectNode am = Json.obj();
                for (cn.genesis.editor.model.AssetMeta m : sess.store.metas()) am.set(m.id, Json.tree(Json.write(m)));
                payload.set("assets", am);
            }
            // 先以目标宽度显示离屏窗口，再做渲染与高度测量（否则布局宽度为 0 会导致高度异常）
            GenesisApp.fx(() -> {
                stage.setWidth(widthCss);
                stage.setHeight(700);
                web.setPrefSize(widthCss, 700);
                web.setMinSize(widthCss, 700);
                web.setMaxSize(widthCss, 700);
                web.resize(widthCss, 700);
                if (!stage.isShowing()) stage.show();
                stage.toBack();
                return null;
            });
            sleep(200);
            Object r = GenesisApp.fx(() -> web.getEngine().executeScript("window.__expRender(" + GenesisApp.jsStr(Json.write(payload)) + ")"));
            if (!"OK".equals(String.valueOf(r))) throw new IOException("渲染文档失败");
            // 等待 JS 报告所有图片加载结束（JS 端最长 30 秒超时后也会置 ready 并暴露剩余未完成数量）
            long deadline = System.currentTimeMillis() + 40_000;
            boolean ready = false;
            while (System.currentTimeMillis() < deadline) {
                Boolean rd = GenesisApp.fx(() -> Boolean.TRUE.equals(web.getEngine().executeScript("window.__expReady === true")));
                if (Boolean.TRUE.equals(rd)) { ready = true; break; }
                sleep(80);
            }
            if (!ready) throw new IOException("导出渲染超时（图片在 40 秒内未加载完成），已中止导出，未生成任何文件");
            int expMissing = toInt(GenesisApp.fx(() -> web.getEngine().executeScript("window.__expMissing || 0")));
            int expFailed = toInt(GenesisApp.fx(() -> web.getEngine().executeScript("window.__expFailed || 0")));
            Log.info("导出渲染检查：图片=" + GenesisApp.fx(() -> web.getEngine().executeScript("document.querySelectorAll('#expMain img').length")) + " 加载失败=" + expFailed + " 未完成=" + expMissing);
            if (expMissing + expFailed > 0) {
                throw new IOException("有 " + (expMissing + expFailed) + " 张图片" + (expMissing > 0 ? "未能在 30 秒内加载完成" : "加载失败")
                        + "，为避免生成缺图/不完整的文件已中止导出。请检查图片是否损坏或过大后重试。");
            }
            sleep(250);
            Object hObj = GenesisApp.fx(() -> web.getEngine().executeScript("window.__expHeight()"));
            int height = ((Number) hObj).intValue();
            if (height < 10) throw new IOException("文章内容为空，无法生成图像");
            if (height > MAX_DOC_CSS_HEIGHT) {
                throw new IOException("文章过长（约 " + height + " 像素高，超过上限 " + MAX_DOC_CSS_HEIGHT + "），无法保证完整导出一张/一组长图。请拆分文章，或改用「单文件 HTML / PDF / 打印」方式导出。");
            }
            double adj = Math.max(0.5, Math.min(4.0, scale));
            int outW = (int) Math.max(1, Math.round(widthCss * adj));
            // 单卷输出高度上限：编码器单边限制与像素总量限制取小
            int maxVolOutH = (int) Math.min(MAX_VOLUME_OUT_PX, Math.floor(MAX_PIXELS / outW));
            if (maxVolOutH < 200) { adj = Math.max(0.25, adj * 0.5); outW = (int) Math.max(1, Math.round(widthCss * adj)); maxVolOutH = (int) Math.min(MAX_VOLUME_OUT_PX, Math.floor(MAX_PIXELS / outW)); }
            int volCssH = Math.max(200, (int) Math.floor(maxVolOutH / adj));
            int volumeCount = (int) Math.ceil(height / (double) volCssH);
            final double fAdj = adj;
            final int fWidth = widthCss;
            List<byte[]> results = new ArrayList<>();
            int curVh = -1;
            for (int v = 0; v < volumeCount; v++) {
                int startCss = v * volCssH;
                int hCss = Math.min(volCssH, height - startCss);
                int vh = Math.min(hCss, VIEWPORT_CSS);
                if (vh != curVh) {
                    final int fvh = vh;
                    GenesisApp.fx(() -> {
                        stage.setWidth(fWidth);
                        stage.setHeight(fvh);
                        web.setPrefSize(fWidth, fvh);
                        web.setMinSize(fWidth, fvh);
                        web.setMaxSize(fWidth, fvh);
                        web.resize(fWidth, fvh);
                        return null;
                    });
                    sleep(450);
                    curVh = vh;
                }
                int outH = (int) Math.max(1, Math.round(hCss * adj));
                BufferedImage total = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = total.createGraphics();
                g.setColor(java.awt.Color.WHITE);
                g.fillRect(0, 0, outW, outH);
                g.dispose();
                int slices = (int) Math.ceil(hCss / (double) vh);
                for (int i = 0; i < slices; i++) {
                    int desiredTop = startCss + i * vh;                       // 本分片顶部的全局 CSS 坐标
                    int wantH = Math.min(vh, startCss + hCss - desiredTop);   // 本分片真正需要的 CSS 高度
                    int maxScroll = Math.max(0, height - vh);
                    final int scroll = Math.min(desiredTop, maxScroll);
                    int cropTopCss = desiredTop - scroll;                     // 在视口内部向下偏移的 CSS 行数（靠文档末尾滚动被夹紧时 > 0）
                    final int sliceCssH = wantH;
                    final int sliceCropTopCss = cropTopCss;
                    GenesisApp.fx(() -> { web.getEngine().executeScript("window.scrollTo(0," + scroll + ")"); return null; });
                    sleep(140);
                    BufferedImage slice = GenesisApp.fx(() -> {
                        SnapshotParameters sp = new SnapshotParameters();
                        sp.setFill(Color.WHITE);
                        sp.setViewport(new Rectangle2D(0, 0, fWidth, vh));
                        sp.setTransform(new Scale(fAdj, fAdj));
                        int iw = (int) Math.max(1, Math.round(fWidth * fAdj));
                        int ih = (int) Math.max(1, Math.round(vh * fAdj));
                        WritableImage wi = new WritableImage(iw, ih);
                        web.snapshot(sp, wi);
                        BufferedImage bi = SwingFXUtils.fromFXImage(wi, null);
                        int y0 = (int) Math.round(sliceCropTopCss * fAdj);
                        int y1 = (int) Math.round((sliceCropTopCss + sliceCssH) * fAdj);
                        int cw = Math.min(bi.getWidth(), iw);
                        y0 = Math.max(0, Math.min(bi.getHeight() - 1, y0));
                        y1 = Math.max(y0 + 1, Math.min(bi.getHeight(), y1));
                        return bi.getSubimage(0, y0, cw, y1 - y0);
                    });
                    Graphics2D g2 = total.createGraphics();
                    int dy = (int) Math.round((desiredTop - startCss) * adj);
                    g2.drawImage(slice, 0, dy, null);
                    g2.dispose();
                    Log.info("导出截图 卷" + (v + 1) + "/" + volumeCount + " 分片 " + (i + 1) + "/" + slices + " scroll=" + scroll + " cropTop=" + sliceCropTopCss + " h=" + sliceCssH);
                }
                byte[] out = encode(total, format, quality);
                Log.info("导出图像完成 卷" + (v + 1) + "/" + volumeCount + ": " + outW + "x" + outH + " 实际倍率=" + adj + " 字节=" + out.length);
                results.add(out);
            }
            return results;
        } finally {
            dispose();
        }
    }

    private static int toInt(Object o) {
        if (o instanceof Number n) return n.intValue();
        try { return Integer.parseInt(String.valueOf(o)); } catch (Exception e) { return 0; }
    }

    /** 渲染整篇为单张图像（兼容旧调用；超长文章请使用 renderVolumes）。format: png | jpg。 */
    public byte[] render(String docJson, String css, String docId, int widthCss, double scale, String format, double quality) throws Exception {
        List<byte[]> parts = renderVolumes(docJson, css, docId, widthCss, scale, format, quality);
        if (parts.size() > 1) Log.warn("render() 被用于超长文章（" + parts.size() + " 卷），仅返回第一卷；请改用 renderVolumes");
        return parts.get(0);
    }

    public void dispose() {
        try {
            GenesisApp.fx(() -> {
                if (stage != null) { try { stage.hide(); stage.close(); } catch (Exception ignored) { } stage = null; }
                web = null;
                return null;
            });
        } catch (Exception ignored) { }
    }

    public static byte[] encode(BufferedImage img, String format, double quality) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        if ("jpg".equalsIgnoreCase(format) || "jpeg".equalsIgnoreCase(format)) {
            BufferedImage rgb = img;
            if (img.getType() != BufferedImage.TYPE_INT_RGB) {
                rgb = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
                Graphics2D g = rgb.createGraphics();
                g.setColor(java.awt.Color.WHITE);
                g.fillRect(0, 0, img.getWidth(), img.getHeight());
                g.drawImage(img, 0, 0, null);
                g.dispose();
            }
            ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
            ImageWriteParam p = writer.getDefaultWriteParam();
            p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            p.setCompressionQuality((float) Math.max(0.3, Math.min(1.0, quality <= 0 ? 0.92 : quality)));
            try (ImageOutputStream ios = ImageIO.createImageOutputStream(bo)) {
                writer.setOutput(ios);
                writer.write(null, new IIOImage(rgb, null, null), p);
            } finally { writer.dispose(); }
        } else {
            ImageIO.write(img, "png", bo);
        }
        return bo.toByteArray();
    }

    /** 把一页/多页图像按 A4 追加到 PDF 文档（每页为图像切片）。 */
    public static void addImagePages(org.apache.pdfbox.pdmodel.PDDocument pdoc, BufferedImage img) throws IOException {
        final float pageW = 595.28f, pageH = 841.89f, margin = 18f;
        float contentW = pageW - margin * 2, contentH = pageH - margin * 2;
        float ratio = contentW / img.getWidth();
        int sliceH = Math.max(1, (int) Math.floor(contentH / ratio));
        int y = 0;
        while (y < img.getHeight()) {
            int h = Math.min(sliceH, img.getHeight() - y);
            BufferedImage sub = img.getSubimage(0, y, img.getWidth(), h);
            org.apache.pdfbox.pdmodel.PDPage page = new org.apache.pdfbox.pdmodel.PDPage(new org.apache.pdfbox.pdmodel.common.PDRectangle(pageW, pageH));
            pdoc.addPage(page);
            org.apache.pdfbox.pdmodel.PDPageContentStream cs = new org.apache.pdfbox.pdmodel.PDPageContentStream(pdoc, page);
            org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject xobj = org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory.createFromImage(pdoc, sub);
            cs.drawImage(xobj, margin, pageH - margin - h * ratio, contentW, h * ratio);
            cs.close();
            y += h;
        }
    }

    /** 把长图按 A4 分页写入 PDF（每页为图像切片）。 */
    public static byte[] toPdf(BufferedImage img) throws IOException {
        try (org.apache.pdfbox.pdmodel.PDDocument pdoc = new org.apache.pdfbox.pdmodel.PDDocument()) {
            addImagePages(pdoc, img);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            pdoc.save(bo);
            return bo.toByteArray();
        }
    }
}
