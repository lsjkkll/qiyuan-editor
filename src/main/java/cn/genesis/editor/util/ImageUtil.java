package cn.genesis.editor.util;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.Locale;

/** 图片工具：格式识别、尺寸探测、缩略图、压缩、裁剪旋转、哈希。 */
public final class ImageUtil {
    private ImageUtil() {}

    public static final int MAX_IMAGE_BYTES = 32 * 1024 * 1024;

    /** 通过魔术字节识别图片类型，不支持返回 null。 */
    public static String sniffMime(byte[] b) {
        if (b == null || b.length < 12) return null;
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "image/jpeg";
        if ((b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G' && b[4] == 0x0D && b[5] == 0x0A && b[6] == 0x1A && b[7] == 0x0A) return "image/png";
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8' && (b[4] == '7' || b[4] == '9') && b[5] == 'a') return "image/gif";
        if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "image/webp";
        if (b[0] == 'B' && b[1] == 'M') return "image/bmp";
        return null;
    }

    public static String extForMime(String mime) {
        if (mime == null) return "bin";
        return switch (mime.toLowerCase(Locale.ROOT)) {
            case "image/jpeg", "image/jpg" -> "jpg";
            case "image/png" -> "png";
            case "image/gif" -> "gif";
            case "image/webp" -> "webp";
            case "image/bmp" -> "bmp";
            default -> "bin";
        };
    }

    public static String mimeForExt(String ext) {
        if (ext == null) return null;
        return switch (ext.toLowerCase(Locale.ROOT)) {
            case "jpg", "jpeg" -> "image/jpeg";
            case "png" -> "image/png";
            case "gif" -> "image/gif";
            case "webp" -> "image/webp";
            case "bmp" -> "image/bmp";
            default -> null;
        };
    }

    /** 是否 WebP 编辑器可显示（WebKit 原生支持 WebP/GIF/JPEG/PNG；BMP 不支持展示）。 */
    public static boolean isSupportedMime(String mime) {
        return "image/jpeg".equals(mime) || "image/png".equals(mime) || "image/gif".equals(mime) || "image/webp".equals(mime);
    }

    /** 探测宽高（int[2]{w,h}），未知返回 {0,0}。 */
    public static int[] probe(byte[] b) {
        String mime = sniffMime(b);
        if (mime == null) return new int[]{0, 0};
        if ("image/webp".equals(mime)) {
            int[] wh = probeWebp(b);
            if (wh != null) return wh;
        }
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(b))) {
            Iterator<ImageReader> it = ImageIO.getImageReaders(in);
            if (it.hasNext()) {
                ImageReader r = it.next();
                try {
                    r.setInput(in);
                    return new int[]{r.getWidth(0), r.getHeight(0)};
                } finally {
                    r.dispose();
                }
            }
        } catch (Exception ignored) { }
        return new int[]{0, 0};
    }

    private static int[] probeWebp(byte[] b) {
        try {
            String chunk = new String(b, 12, 4, java.nio.charset.StandardCharsets.US_ASCII);
            switch (chunk) {
                case "VP8X": {
                    int w = 1 + ((b[24] & 0xFF) | ((b[25] & 0xFF) << 8) | ((b[26] & 0xFF) << 16));
                    int h = 1 + ((b[27] & 0xFF) | ((b[28] & 0xFF) << 8) | ((b[29] & 0xFF) << 16));
                    return new int[]{w, h};
                }
                case "VP8 ": {
                    if ((b[23] & 0xFF) == 0x9D && (b[24] & 0xFF) == 0x01 && (b[25] & 0xFF) == 0x2A) {
                        int w = (b[26] & 0xFF | ((b[27] & 0xFF) << 8)) & 0x3FFF;
                        int h = (b[28] & 0xFF | ((b[29] & 0xFF) << 8)) & 0x3FFF;
                        return new int[]{w, h};
                    }
                    break;
                }
                case "VP8L": {
                    if ((b[20] & 0xFF) == 0x2F) {
                        int bits = (b[21] & 0xFF) | ((b[22] & 0xFF) << 8) | ((b[23] & 0xFF) << 16) | ((b[24] & 0xFF) << 24);
                        int w = 1 + (bits & 0x3FFF);
                        int h = 1 + ((bits >> 14) & 0x3FFF);
                        return new int[]{w, h};
                    }
                    break;
                }
                default:
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** 解码第一帧为 BufferedImage；失败返回 null。 */
    public static BufferedImage decode(byte[] b) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(b))) {
            Iterator<ImageReader> it = ImageIO.getImageReaders(in);
            if (it.hasNext()) {
                ImageReader r = it.next();
                try {
                    r.setInput(in);
                    return r.read(0);
                } finally {
                    r.dispose();
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** 按最大边等比缩放生成缩略图（PNG 透明保留为 png，其余输出 jpeg）。失败返回 null。 */
    public static byte[] thumbnail(byte[] b, int maxSide) {
        BufferedImage src = decode(b);
        if (src == null) return null;
        int w = src.getWidth(), h = src.getHeight();
        double scale = Math.min(1.0, (double) maxSide / Math.max(w, h));
        int nw = Math.max(1, (int) Math.round(w * scale)), nh = Math.max(1, (int) Math.round(h * scale));
        boolean alpha = src.getColorModel().hasAlpha();
        BufferedImage dst = new BufferedImage(nw, nh, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = dst.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(src, 0, 0, nw, nh, null);
        g.dispose();
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            if (alpha) ImageIO.write(dst, "png", bo);
            else writeJpeg(dst, 0.82f, bo);
            return bo.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    public static void writeJpeg(BufferedImage img, float quality, ByteArrayOutputStream out) throws java.io.IOException {
        BufferedImage rgb = img;
        if (img.getType() != BufferedImage.TYPE_INT_RGB && img.getType() != BufferedImage.TYPE_3BYTE_BGR) {
            rgb = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, img.getWidth(), img.getHeight());
            g.drawImage(img, 0, 0, null);
            g.dispose();
        }
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ImageWriteParam p = writer.getDefaultWriteParam();
        p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        p.setCompressionQuality(Math.max(0.1f, Math.min(1f, quality)));
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            writer.write(null, new IIOImage(rgb, null, null), p);
        } finally {
            writer.dispose();
        }
    }

    /**
     * 导出时按压缩设置重编码图片。quality>=1 且 maxWidth<=0 时返回原字节。
     * GIF 与无法解码的图片保持原样，避免破坏动画。
     */
    public static byte[] recompress(byte[] b, String mime, double quality, int maxWidth) {
        if ((quality >= 0.999 && maxWidth <= 0) || "image/gif".equals(mime)) return b;
        BufferedImage src = decode(b);
        if (src == null) return b;
        int w = src.getWidth(), h = src.getHeight();
        // maxWidth 语义为“最长边上限”：宽度或高度任一超过上限都按最长边等比缩放（竖版长图同样生效）
        int longest = Math.max(w, h);
        double scale = maxWidth > 0 && longest > maxWidth ? (double) maxWidth / longest : 1.0;
        if (scale < 1.0) {
            int nw = (int) Math.round(w * scale), nh = Math.max(1, (int) Math.round(h * scale));
            boolean alpha = src.getColorModel().hasAlpha() && "image/png".equals(mime);
            BufferedImage dst = new BufferedImage(nw, nh, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
            Graphics2D g = dst.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(src, 0, 0, nw, nh, null);
            g.dispose();
            src = dst;
        }
        boolean alpha = src.getColorModel().hasAlpha();
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            if ("image/png".equals(mime)) {
                if (quality < 0.999) {
                    // PNG 无有损质量参数：通过缩放后的亮度? 保持 PNG 无损，跳过质量。
                }
                ImageIO.write(src, "png", bo);
            } else {
                writeJpeg(src, (float) quality, bo);
            }
            byte[] out = bo.toByteArray();
            // 压缩后反而更大时保留原图
            return out.length < b.length ? out : b;
        } catch (Exception e) {
            return b;
        }
    }

    /** 非破坏性裁剪 + 旋转：返回新图字节（原资源保持不变）。crop 为 [l,t,r,b] 0~1 比例，rot 为顺时针角度（0/90/180/270）。 */
    public static byte[] cropRotate(byte[] b, String mime, double l, double t, double r, double bt, int rot) {
        BufferedImage src = decode(b);
        if (src == null) return null;
        int w = src.getWidth(), h = src.getHeight();
        int x = (int) Math.round(w * clamp01(l)), y = (int) Math.round(h * clamp01(t));
        int cw = Math.max(1, (int) Math.round(w * (1 - clamp01(l) - clamp01(r))));
        int ch = Math.max(1, (int) Math.round(h * (1 - clamp01(t) - clamp01(bt))));
        if (x + cw > w) cw = w - x;
        if (y + ch > h) ch = h - y;
        BufferedImage cut = src.getSubimage(x, y, Math.max(1, cw), Math.max(1, ch));
        int deg = ((rot % 360) + 360) % 360;
        BufferedImage out;
        if (deg == 0) {
            out = new BufferedImage(cut.getWidth(), cut.getHeight(), BufferedImage.TYPE_INT_ARGB);
            out.getGraphics().drawImage(cut, 0, 0, null);
        } else {
            boolean swap = deg == 90 || deg == 270;
            int ow = swap ? cut.getHeight() : cut.getWidth();
            int oh = swap ? cut.getWidth() : cut.getHeight();
            out = new BufferedImage(ow, oh, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = out.createGraphics();
            AffineTransform at = new AffineTransform();
            switch (deg) {
                case 90 -> { at.translate(ow, 0); at.rotate(Math.toRadians(90)); }
                case 180 -> { at.translate(ow, oh); at.rotate(Math.toRadians(180)); }
                case 270 -> { at.translate(0, oh); at.rotate(Math.toRadians(270)); }
                default -> {}
            }
            g.drawImage(cut, at, null);
            g.dispose();
        }
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            boolean keepAlpha = out.getColorModel().hasAlpha() && ("image/png".equals(mime) || "image/webp".equals(mime) || "image/gif".equals(mime));
            if (keepAlpha || "image/png".equals(mime)) ImageIO.write(out, "png", bo);
            else writeJpeg(out, 0.92f, bo);
            return bo.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private static double clamp01(double v) { return Math.max(0, Math.min(1, v)); }

    public static String sha256Hex(byte[] b) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(b);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16; i++) sb.append(String.format("%02x", d[i]));
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }
}
