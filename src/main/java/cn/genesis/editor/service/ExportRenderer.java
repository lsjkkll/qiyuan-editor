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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 长图 / PDF 导出渲染器：使用一个离屏隐藏 WebView 加载 export.html，按视口高度分段滚动截图后拼接成整张图。
 * 所有 WebView 操作都在 JavaFX 线程执行；调用方应在后台线程调用本类方法。
 */
public final class ExportRenderer {
    private static final double MAX_PIXELS = 90_000_000.0;
    private static final int VIEWPORT_CSS = 1400;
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

    /** 渲染整篇为图像。format: png | jpg。 */
    public byte[] render(String docJson, String css, String docId, int widthCss, double scale, String format, double quality) throws Exception {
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
            long deadline = System.currentTimeMillis() + 15000;
            while (System.currentTimeMillis() < deadline) {
                Boolean ready = GenesisApp.fx(() -> Boolean.TRUE.equals(web.getEngine().executeScript("window.__expReady === true")));
                if (Boolean.TRUE.equals(ready)) break;
                sleep(80);
            }
            sleep(250);
            Object hObj = GenesisApp.fx(() -> web.getEngine().executeScript("window.__expHeight()"));
            int height = ((Number) hObj).intValue();
            if (height < 10) throw new IOException("文章内容为空，无法生成图像");
            if (height > 120_000) height = 120_000;
            int viewportH = Math.min(height, VIEWPORT_CSS);
            double adj = Math.max(0.5, scale);
            double pxW = widthCss * adj, pxH = height * adj;
            if (pxW * pxH > MAX_PIXELS) {
                adj = Math.sqrt(MAX_PIXELS / ((double) widthCss * height));
            }
            // 图像编码器（JPEG）对单边尺寸有上限（约 65500px），超长文章自动降低倍率
            if (height * adj > 64000.0) adj = 64000.0 / height;
            if (adj < 0.2) adj = 0.2;
            if (adj > scale) adj = scale;
            final double fAdj = adj;
            final int vh = viewportH;
            final int fWidth = widthCss;
            int outW = (int) Math.max(1, Math.round(widthCss * adj));
            int outH = (int) Math.max(1, Math.round(height * adj));
            BufferedImage total = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = total.createGraphics();
            g.setColor(java.awt.Color.WHITE);
            g.fillRect(0, 0, outW, outH);
            g.dispose();
            GenesisApp.fx(() -> {
                stage.setWidth(fWidth);
                stage.setHeight(vh);
                web.setPrefSize(fWidth, vh);
                web.setMinSize(fWidth, vh);
                web.setMaxSize(fWidth, vh);
                web.resize(fWidth, vh);
                return null;
            });
            sleep(450);
            int slices = (int) Math.ceil(height / (double) viewportH);
            for (int i = 0; i < slices; i++) {
                final int offset = Math.min(i * viewportH, Math.max(0, height - viewportH));
                GenesisApp.fx(() -> { web.getEngine().executeScript("window.scrollTo(0," + offset + ")"); return null; });
                sleep(150);
                final int sliceCssH = Math.min(viewportH, height - offset);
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
                    int cw = Math.min(bi.getWidth(), iw);
                    int ch = Math.max(1, Math.min(bi.getHeight(), (int) Math.round(sliceCssH * fAdj)));
                    return bi.getSubimage(0, 0, cw, ch);
                });
                Graphics2D g2 = total.createGraphics();
                int dy = (int) Math.round(offset * adj);
                g2.drawImage(slice, 0, dy, null);
                g2.dispose();
                Log.info("导出截图分片 " + (i + 1) + "/" + slices + " offset=" + offset);
            }
            byte[] out = encode(total, format, quality);
            Log.info("导出图像完成: " + outW + "x" + outH + " 实际倍率=" + adj + " 字节=" + out.length);
            return out;
        } finally {
            dispose();
        }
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

    /** 把长图按 A4 分页写入 PDF（每页为图像切片）。 */
    public static byte[] toPdf(BufferedImage img) throws IOException {
        try (org.apache.pdfbox.pdmodel.PDDocument pdoc = new org.apache.pdfbox.pdmodel.PDDocument()) {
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
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            pdoc.save(bo);
            return bo.toByteArray();
        }
    }
}
