package mangapagessplitter.image;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class GrayPagesTest {

    /** A 4-bit palette of 16 evenly spaced grays, as pngquant-style scans use. */
    static BufferedImage grayPalettePage(int w, int h) {
        byte[] levels = new byte[16];
        for (int i = 0; i < 16; i++) levels[i] = (byte) (i * 17);
        IndexColorModel palette = new IndexColorModel(4, 16, levels, levels, levels);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_BINARY, palette);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) img.getRaster().setSample(x, y, 0, (x / 8 + y / 8) % 16);
        }
        return img;
    }

    private static int sample(BufferedImage gray, int x, int y) {
        return gray.getRaster().getSample(x, y, 0);
    }

    @Test
    void eightBitGrayIsReturnedAsIs() {
        BufferedImage gray = new BufferedImage(4, 4, BufferedImage.TYPE_BYTE_GRAY);
        assertSame(gray, GrayPages.toByteGray(gray));
    }

    @Test
    void colourPagesAreReturnedAsIs() {
        BufferedImage rgb = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        BufferedImage argb = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
        // The default 8-bit palette holds colours.
        BufferedImage indexed = new BufferedImage(4, 4, BufferedImage.TYPE_BYTE_INDEXED);
        assertSame(rgb, GrayPages.toByteGray(rgb));
        assertSame(argb, GrayPages.toByteGray(argb));
        assertSame(indexed, GrayPages.toByteGray(indexed));
    }

    @Test
    void grayPaletteKeepsEveryShadeExactly() {
        BufferedImage out = GrayPages.toByteGray(grayPalettePage(64, 64));
        assertEquals(BufferedImage.TYPE_BYTE_GRAY, out.getType());
        assertEquals(0, sample(out, 0, 0));
        assertEquals(17, sample(out, 8, 0));
        assertEquals(7 * 17, sample(out, 56, 0));
        assertEquals(14 * 17, sample(out, 60, 60));
    }

    @Test
    void oneBitBlackAndWhiteBecomesGray() {
        BufferedImage bw = new BufferedImage(8, 8, BufferedImage.TYPE_BYTE_BINARY);
        bw.setRGB(3, 3, 0xffffffff);
        BufferedImage out = GrayPages.toByteGray(bw);
        assertEquals(BufferedImage.TYPE_BYTE_GRAY, out.getType());
        assertEquals(255, sample(out, 3, 3));
        assertEquals(0, sample(out, 0, 0));
    }

    @Test
    void sixteenBitGrayKeepsItsTopEightBits() {
        BufferedImage deep = new BufferedImage(4, 4, BufferedImage.TYPE_USHORT_GRAY);
        deep.getRaster().setSample(1, 1, 0, 0x8080);
        BufferedImage out = GrayPages.toByteGray(deep);
        assertEquals(BufferedImage.TYPE_BYTE_GRAY, out.getType());
        assertEquals(0x80, sample(out, 1, 1));
    }

    /** Gray with an alpha band, the layout ImageIO gives a PNG of colour type 4. */
    static BufferedImage grayAlphaPage(int w, int h, int shade, int alpha) {
        java.awt.image.ComponentColorModel model = new java.awt.image.ComponentColorModel(
                java.awt.color.ColorSpace.getInstance(java.awt.color.ColorSpace.CS_GRAY), true, false,
                java.awt.Transparency.TRANSLUCENT, java.awt.image.DataBuffer.TYPE_BYTE);
        java.awt.image.WritableRaster raster = model.createCompatibleWritableRaster(w, h);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                raster.setSample(x, y, 0, shade);
                raster.setSample(x, y, 1, alpha);
            }
        }
        return new BufferedImage(model, raster, false, null);
    }

    @Test
    void opaqueGrayWithAnAlphaBandIsScaledAsPlainGray() {
        BufferedImage out = GrayPages.forScaling(grayAlphaPage(8, 8, 128, 255));
        assertEquals(BufferedImage.TYPE_BYTE_GRAY, out.getType());
        assertEquals(128, sample(out, 3, 3));
    }

    @Test
    void translucentGrayKeepsItsShadeAndAlphaForScaling() {
        BufferedImage out = GrayPages.forScaling(grayAlphaPage(8, 8, 128, 100));
        assertEquals(BufferedImage.TYPE_INT_ARGB, out.getType());
        assertEquals((100 << 24) | 0x808080, out.getRGB(3, 3));
    }

    @Test
    void colourWithAlphaIsLeftAloneForScaling() {
        BufferedImage argb = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
        assertSame(argb, GrayPages.forScaling(argb));
    }

    @Test
    void transparentPaletteEntriesBecomeWhite() {
        byte[] levels = {0, (byte) 100};
        byte[] alpha = {0, (byte) 255};
        IndexColorModel palette = new IndexColorModel(1, 2, levels, levels, levels, alpha);
        BufferedImage img = new BufferedImage(4, 4, BufferedImage.TYPE_BYTE_BINARY, palette);
        img.getRaster().setSample(2, 2, 0, 1);
        BufferedImage out = GrayPages.toByteGray(img);
        assertEquals(255, sample(out, 0, 0), "transparent black must show the white paper");
        assertEquals(100, sample(out, 2, 2));
    }
}
