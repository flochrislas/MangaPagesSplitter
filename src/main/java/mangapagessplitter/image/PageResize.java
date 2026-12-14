package mangapagessplitter.image;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;

/**
 * Shrinks a page to a target height, keeping its aspect ratio. Pure and
 * in-memory, like {@link PageTransform}. Pages are never enlarged.
 */
public final class PageResize {

    private PageResize() {}

    /**
     * Returns {@code img} scaled down so that it is {@code targetHeight} pixels high,
     * or {@code img} itself when it is already that high or lower (or when
     * {@code targetHeight} is not positive).
     */
    public static BufferedImage toHeight(BufferedImage img, int targetHeight) {
        int width = img.getWidth();
        int height = img.getHeight();
        if (targetHeight <= 0 || height <= targetHeight) {
            return img;
        }
        int targetWidth = widthFor(width, height, targetHeight);
        // Opaque gray-only pages in a palette, 1-bit or 16-bit layout are scaled as 8-bit
        // grayscale: blending them in RGB would triple the data and cancel the saving.
        // Gray pages with transparency are unpacked by hand for the same reason, and
        // because drawing them would run their shades through a colour conversion.
        img = GrayPages.forScaling(img);
        int type = outputType(img);

        // Halve repeatedly while the result stays above the target: each step averages
        // 2x2 pixels, which a single bicubic pass over a large reduction would skip,
        // producing moire on screentones.
        BufferedImage current = img;
        while (current.getHeight() / 2 >= targetHeight && current.getWidth() / 2 >= targetWidth) {
            current = draw(current, current.getWidth() / 2, current.getHeight() / 2, type,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        }
        if (current.getWidth() == targetWidth && current.getHeight() == targetHeight) {
            return current;
        }
        return draw(current, targetWidth, targetHeight, type, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
    }

    /** Width that keeps the ratio of a {@code width} x {@code height} page at {@code targetHeight}. */
    public static int widthFor(int width, int height, int targetHeight) {
        return (int) Math.max(1, Math.round((double) width * targetHeight / height));
    }

    /**
     * Grayscale stays grayscale (smaller files), transparency is kept, everything
     * else (colour palettes, custom layouts) becomes plain RGB so it can be blended.
     */
    private static int outputType(BufferedImage img) {
        if (img.getType() == BufferedImage.TYPE_BYTE_GRAY) {
            return BufferedImage.TYPE_BYTE_GRAY;
        }
        return img.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
    }

    private static BufferedImage draw(BufferedImage src, int width, int height, int type, Object interpolation) {
        BufferedImage dst = new BufferedImage(width, height, type);
        Graphics2D g = dst.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, interpolation);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(src, 0, 0, width, height, null);
        } finally {
            g.dispose();
        }
        return dst;
    }
}
