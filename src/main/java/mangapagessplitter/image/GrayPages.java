package mangapagessplitter.image;

import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.awt.image.IndexColorModel;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;

/**
 * Recognises pages that only hold shades of gray although they are not stored as
 * plain 8-bit grayscale (palette, 1-bit, 16-bit, gray with transparency) and
 * turns them into 8-bit grayscale. Manga pages are mostly of this kind, and one
 * gray channel makes much smaller files than three colour channels.
 *
 * <p>Sample values are copied as they are, never through a colour conversion,
 * so a shade keeps its exact value.
 */
final class GrayPages {

    private GrayPages() {}

    /**
     * Returns an 8-bit grayscale copy of {@code img} when it is gray-only in another
     * layout, flattening any transparency onto white; returns {@code img} itself
     * when it is already 8-bit grayscale or holds colour.
     */
    static BufferedImage toByteGray(BufferedImage img) {
        if (img.getType() == BufferedImage.TYPE_BYTE_GRAY) {
            return img;
        }
        ColorModel model = img.getColorModel();
        if (model instanceof IndexColorModel palette) {
            return isGrayPalette(palette) ? fromPalette(img, palette) : img;
        }
        if (model.getColorSpace().getType() == ColorSpace.TYPE_GRAY && model.getNumColorComponents() == 1) {
            return fromGraySamples(img, model);
        }
        return img;
    }

    /**
     * Prepares a page for scaling. Opaque gray-only pages become 8-bit grayscale;
     * gray pages with real transparency become ARGB with their exact shades (drawing
     * them directly would brighten them through a colour conversion); anything else
     * is returned as is.
     */
    static BufferedImage forScaling(BufferedImage img) {
        ColorModel model = img.getColorModel();
        if (!model.hasAlpha()) {
            return toByteGray(img);
        }
        if (model instanceof IndexColorModel
                || model.getColorSpace().getType() != ColorSpace.TYPE_GRAY
                || model.getNumColorComponents() != 1 || img.getRaster().getNumBands() < 2) {
            return img;
        }
        int width = img.getWidth();
        int height = img.getHeight();
        Raster in = img.getRaster();
        int grayBits = model.getComponentSize(0);
        int alphaBits = model.getComponentSize(1);
        boolean premultiplied = model.isAlphaPremultiplied();
        BufferedImage argb = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        int[] gray = new int[width];
        int[] alpha = new int[width];
        int[] pixels = new int[width];
        boolean opaque = true;
        for (int y = 0; y < height; y++) {
            in.getSamples(0, y, width, 1, 0, gray);
            in.getSamples(0, y, width, 1, 1, alpha);
            for (int x = 0; x < width; x++) {
                int a = toEightBits(alpha[x], alphaBits);
                int value = toEightBits(gray[x], grayBits);
                if (premultiplied && a > 0) {
                    value = Math.min(255, value * 255 / a);
                }
                opaque &= a == 255;
                pixels[x] = (a << 24) | (value << 16) | (value << 8) | value;
            }
            argb.setRGB(0, y, width, 1, pixels, 0, width);
        }
        // An alpha band that hides nothing is dropped: one channel instead of four.
        return opaque ? toByteGray(img) : argb;
    }

    /**
     * Flattens a page with transparency onto white as 8-bit grayscale when every one
     * of its pixels is a shade of gray; returns {@code null} when it holds colour.
     */
    static BufferedImage grayArgbOnWhite(BufferedImage img) {
        int width = img.getWidth();
        int height = img.getHeight();
        BufferedImage gray = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        WritableRaster out = gray.getRaster();
        int[] pixels = new int[width];
        for (int y = 0; y < height; y++) {
            img.getRGB(0, y, width, 1, pixels, 0, width);
            for (int x = 0; x < width; x++) {
                int argb = pixels[x];
                int blue = argb & 0xFF;
                if (blue != ((argb >> 8) & 0xFF) || blue != ((argb >> 16) & 0xFF)) {
                    return null;
                }
                pixels[x] = onWhite(blue, argb >>> 24);
            }
            out.setSamples(0, y, width, 1, 0, pixels);
        }
        return gray;
    }

    private static boolean isGrayPalette(IndexColorModel palette) {
        for (int i = 0; i < palette.getMapSize(); i++) {
            int red = palette.getRed(i);
            if (red != palette.getGreen(i) || red != palette.getBlue(i)) {
                return false;
            }
        }
        return true;
    }

    private static BufferedImage fromPalette(BufferedImage img, IndexColorModel palette) {
        int size = palette.getMapSize();
        int[] shade = new int[size];
        for (int i = 0; i < size; i++) {
            shade[i] = onWhite(palette.getRed(i), palette.getAlpha(i));
        }
        int width = img.getWidth();
        int height = img.getHeight();
        BufferedImage gray = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        Raster in = img.getRaster();
        WritableRaster out = gray.getRaster();
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            in.getSamples(0, y, width, 1, 0, row);
            for (int x = 0; x < width; x++) {
                row[x] = row[x] < size ? shade[row[x]] : 0;
            }
            out.setSamples(0, y, width, 1, 0, row);
        }
        return gray;
    }

    /** 16-bit gray, or gray with an alpha band, of any sample depth. */
    private static BufferedImage fromGraySamples(BufferedImage img, ColorModel model) {
        int width = img.getWidth();
        int height = img.getHeight();
        Raster in = img.getRaster();
        boolean alpha = model.hasAlpha() && in.getNumBands() >= 2;
        int grayBits = model.getComponentSize(0);
        int alphaBits = alpha ? model.getComponentSize(1) : 8;
        boolean premultiplied = model.isAlphaPremultiplied();
        BufferedImage gray = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        WritableRaster out = gray.getRaster();
        int[] row = new int[width];
        int[] alphaRow = new int[width];
        for (int y = 0; y < height; y++) {
            in.getSamples(0, y, width, 1, 0, row);
            if (alpha) {
                in.getSamples(0, y, width, 1, 1, alphaRow);
            }
            for (int x = 0; x < width; x++) {
                int value = toEightBits(row[x], grayBits);
                if (alpha) {
                    int a = toEightBits(alphaRow[x], alphaBits);
                    value = premultiplied ? Math.min(255, value + 255 - a) : onWhite(value, a);
                }
                row[x] = value;
            }
            out.setSamples(0, y, width, 1, 0, row);
        }
        return gray;
    }

    private static int toEightBits(int sample, int bits) {
        if (bits == 8) {
            return sample;
        }
        return bits > 8 ? sample >> (bits - 8) : sample * 255 / ((1 << bits) - 1);
    }

    /** The shade seen when {@code value} with opacity {@code alpha} (0-255) lies on white paper. */
    private static int onWhite(int value, int alpha) {
        return (value * alpha + 255 * (255 - alpha) + 127) / 255;
    }
}
