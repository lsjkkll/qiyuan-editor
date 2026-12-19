package cn.genesis.editor.service;

import cn.genesis.editor.util.ImageUtil;
import cn.genesis.editor.util.Log;
import com.fasterxml.jackson.databind.node.ObjectNode;
import cn.genesis.editor.util.Json;

import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;

/**
 * 系统剪贴板：写入富文本（text/html + 纯文本，Windows 下由 JDK 生成 CF_HTML）与读取剪贴板图片。
 */
public final class ClipboardService {
    private static final DataFlavor HTML_FLAVOR;

    static {
        DataFlavor f;
        try {
            f = new DataFlavor("text/html;class=java.lang.String;charset=UTF-8");
        } catch (Exception e) {
            try { f = new DataFlavor("text/html;class=java.lang.String"); } catch (Exception e2) { f = null; }
        }
        HTML_FLAVOR = f;
    }

    private Clipboard clipboard() {
        return Toolkit.getDefaultToolkit().getSystemClipboard();
    }

    /** 写入富文本：html 为正文片段，plain 为纯文本回退。 */
    public String copyRich(String html, String plain) {
        ObjectNode res = Json.obj();
        try {
            final String h = html == null ? "" : html;
            final String p = plain == null ? "" : plain;
            Transferable t = new Transferable() {
                @Override public DataFlavor[] getTransferDataFlavors() {
                    return HTML_FLAVOR != null ? new DataFlavor[]{HTML_FLAVOR, DataFlavor.stringFlavor} : new DataFlavor[]{DataFlavor.stringFlavor};
                }
                @Override public boolean isDataFlavorSupported(DataFlavor flavor) {
                    return DataFlavor.stringFlavor.equals(flavor) || (HTML_FLAVOR != null && HTML_FLAVOR.equals(flavor));
                }
                @Override public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException {
                    if (HTML_FLAVOR != null && HTML_FLAVOR.equals(flavor)) return h;
                    if (DataFlavor.stringFlavor.equals(flavor)) return p;
                    throw new UnsupportedFlavorException(flavor);
                }
            };
            clipboard().setContents(t, null);
            res.put("ok", true);
        } catch (Throwable e) {
            Log.error("写入剪贴板失败", e);
            res.put("ok", false);
            res.put("error", String.valueOf(e.getMessage()));
        }
        return Json.write(res);
    }

    public void copyText(String text) {
        try {
            clipboard().setContents(new StringSelection(text == null ? "" : text), null);
        } catch (Throwable e) {
            Log.warn("写入剪贴板文本失败: " + e.getMessage());
        }
    }

    /** 尝试从系统剪贴板读取图片（截图或复制的图片文件），转为 PNG 字节；没有图片时返回 null。 */
    public byte[] clipboardImagePng() {
        try {
            Clipboard cb = clipboard();
            if (!cb.isDataFlavorAvailable(DataFlavor.imageFlavor)) return null;
            Object o = cb.getData(DataFlavor.imageFlavor);
            Image img = (Image) o;
            if (img == null) return null;
            int w = img.getWidth(null), h = img.getHeight(null);
            if (w <= 0 || h <= 0) return null;
            BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = bi.createGraphics();
            g.drawImage(img, 0, 0, null);
            g.dispose();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            javax.imageio.ImageIO.write(bi, "png", bo);
            return bo.toByteArray();
        } catch (Throwable e) {
            Log.warn("读取剪贴板图片失败: " + e.getMessage());
            return null;
        }
    }

    /** 读取剪贴板纯文本（用于测试/诊断）。 */
    public String clipboardText() {
        try {
            Clipboard cb = clipboard();
            if (cb.isDataFlavorAvailable(DataFlavor.stringFlavor)) return String.valueOf(cb.getData(DataFlavor.stringFlavor));
            if (cb.isDataFlavorAvailable(DataFlavor.plainTextFlavor)) {
                Object o = cb.getData(DataFlavor.plainTextFlavor);
                if (o instanceof InputStream in) return new String(in.readAllBytes(), StandardCharsets.UTF_8);
                if (o instanceof java.io.Reader r) {
                    StringBuilder sb = new StringBuilder(); int c; while ((c = r.read()) >= 0) sb.append((char) c); return sb.toString();
                }
            }
        } catch (Throwable e) { Log.warn("读取剪贴板失败: " + e.getMessage()); }
        return null;
    }
}
