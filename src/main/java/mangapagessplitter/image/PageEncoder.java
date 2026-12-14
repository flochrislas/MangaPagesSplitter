package mangapagessplitter.image;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Locale;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/**
 * Writes one page to disk. JPEG pages are written at an explicit quality; every
 * other format goes through the default {@link ImageIO} encoder.
 */
public final class PageEncoder {

    public static final int MIN_JPEG_QUALITY = 50;
    public static final int MAX_JPEG_QUALITY = 100;
    public static final int DEFAULT_JPEG_QUALITY = 85;

    private PageEncoder() {}

    /**
     * Extension (without dot, lower case) a page is written with, given the
     * extension of its source: PNG becomes {@code jpg} when the conversion is on.
     */
    public static String outputExtension(String sourceExtension, boolean convertPngToJpeg) {
        String ext = sourceExtension.toLowerCase(Locale.ROOT);
        return convertPngToJpeg && ext.equals("png") ? "jpg" : ext;
    }

    /** True for the extensions written by the JPEG encoder. */
    public static boolean isJpeg(String format) {
        return format.equalsIgnoreCase("jpg") || format.equalsIgnoreCase("jpeg");
    }

    /**
     * Writes {@code img} to {@code file} in {@code format} (a file extension).
     *
     * @param jpegQuality 1 to 100, used for JPEG only
     * @throws IOException when the file cannot be written or no encoder exists for
     *         {@code format} (e.g. webp)
     */
    public static void write(BufferedImage img, String format, int jpegQuality, Path file) throws IOException {
        if (isJpeg(format)) {
            writeJpeg(img, jpegQuality, file);
        } else if (!ImageIO.write(img, format, file.toFile())) {
            throw new IOException("no encoder for ." + format);
        }
    }

    private static void writeJpeg(BufferedImage img, int quality, Path file) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            throw new IOException("no encoder for .jpg");
        }
        ImageWriter writer = writers.next();
        try (OutputStream out = Files.newOutputStream(file);
             ImageOutputStream stream = new MemoryCacheImageOutputStream(out)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(Math.max(1, Math.min(100, quality)) / 100f);
            writer.setOutput(stream);
            writer.write(null, new IIOImage(jpegCompatible(img), null, null), param);
        } finally {
            writer.dispose();
        }
    }

    /**
     * JPEG holds 8-bit gray or RGB only. Gray-only pages in another layout become
     * 8-bit gray (one channel instead of three); anything else is redrawn as RGB.
     * Transparent areas end up white, the paper colour.
     */
    private static BufferedImage jpegCompatible(BufferedImage img) {
        img = GrayPages.toByteGray(img);
        if (img.getColorModel().hasAlpha()) {
            // A gray page that was unpacked to ARGB for scaling is still a gray page.
            BufferedImage gray = GrayPages.grayArgbOnWhite(img);
            if (gray != null) {
                return gray;
            }
        }
        int type = img.getType();
        if (type == BufferedImage.TYPE_BYTE_GRAY || type == BufferedImage.TYPE_INT_RGB
                || type == BufferedImage.TYPE_3BYTE_BGR) {
            return img;
        }
        BufferedImage rgb = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = rgb.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, rgb.getWidth(), rgb.getHeight());
            g.drawImage(img, 0, 0, null);
        } finally {
            g.dispose();
        }
        return rgb;
    }
}
