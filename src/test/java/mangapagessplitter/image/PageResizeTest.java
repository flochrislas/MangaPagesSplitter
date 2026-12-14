package mangapagessplitter.image;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PageResizeTest {

    private static BufferedImage filled(int w, int h, int type, int argb) {
        BufferedImage img = new BufferedImage(w, h, type);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) img.setRGB(x, y, argb);
        }
        return img;
    }

    @Test
    void tallerPageIsShrunkToTheTargetHeightKeepingItsRatio() {
        BufferedImage out = PageResize.toHeight(filled(1400, 2000, BufferedImage.TYPE_INT_RGB, 0xff808080), 1000);
        assertEquals(1000, out.getHeight());
        assertEquals(700, out.getWidth());
    }

    @Test
    void widthIsRoundedToTheNearestPixel() {
        BufferedImage out = PageResize.toHeight(filled(1001, 1500, BufferedImage.TYPE_INT_RGB, 0xff808080), 1000);
        assertEquals(1000, out.getHeight());
        assertEquals(667, out.getWidth());
    }

    @Test
    void pageAtOrBelowTheTargetIsReturnedUntouched() {
        BufferedImage same = filled(700, 1000, BufferedImage.TYPE_INT_RGB, 0xff808080);
        BufferedImage smaller = filled(350, 500, BufferedImage.TYPE_INT_RGB, 0xff808080);
        assertSame(same, PageResize.toHeight(same, 1000));
        assertSame(smaller, PageResize.toHeight(smaller, 1000));
    }

    @Test
    void nonPositiveTargetMeansNoResize() {
        BufferedImage img = filled(700, 1000, BufferedImage.TYPE_INT_RGB, 0xff808080);
        assertSame(img, PageResize.toHeight(img, 0));
        assertSame(img, PageResize.toHeight(img, -5));
    }

    @Test
    void wideSpreadGetsTheTargetHeightAndStaysWide() {
        BufferedImage out = PageResize.toHeight(filled(2800, 2000, BufferedImage.TYPE_INT_RGB, 0xff808080), 1000);
        assertEquals(1000, out.getHeight());
        assertEquals(1400, out.getWidth());
    }

    @Test
    void grayscalePageStaysGrayscaleWithTheSameShade() {
        BufferedImage gray = new BufferedImage(600, 900, BufferedImage.TYPE_BYTE_GRAY);
        for (int y = 0; y < 900; y++) {
            for (int x = 0; x < 600; x++) gray.getRaster().setSample(x, y, 0, 128);
        }
        BufferedImage out = PageResize.toHeight(gray, 400);
        assertEquals(BufferedImage.TYPE_BYTE_GRAY, out.getType());
        int shade = out.getRaster().getSample(100, 100, 0);
        assertTrue(Math.abs(shade - 128) <= 1, "mid-grey changed to " + shade);
    }

    @Test
    void grayPalettePageIsScaledAsGrayscaleNotRgb() {
        BufferedImage out = PageResize.toHeight(GrayPagesTest.grayPalettePage(600, 900), 450);
        assertEquals(BufferedImage.TYPE_BYTE_GRAY, out.getType());
        assertEquals(450, out.getHeight());
        assertEquals(300, out.getWidth());
        // Source pixel (4, 4) has palette index 0 (black); (12, 4) has index 1 (17).
        assertTrue(out.getRaster().getSample(1, 1, 0) <= 2, "black block changed");
        assertTrue(Math.abs(out.getRaster().getSample(5, 1, 0) - 17) <= 2, "shade 17 changed");
    }

    @Test
    void grayPageWithTransparencyKeepsItsShade() {
        BufferedImage out = PageResize.toHeight(GrayPagesTest.grayAlphaPage(600, 900, 128, 100), 450);
        assertTrue(out.getColorModel().hasAlpha());
        int argb = out.getRGB(100, 100);
        assertTrue(Math.abs((argb & 0xff) - 128) <= 1, "shade changed to " + (argb & 0xff));
        assertTrue(Math.abs((argb >>> 24) - 100) <= 1, "alpha changed to " + (argb >>> 24));
    }

    @Test
    void opaqueGrayPageWithAnAlphaBandKeepsItsShade() {
        BufferedImage out = PageResize.toHeight(GrayPagesTest.grayAlphaPage(600, 900, 128, 255), 450);
        assertEquals(BufferedImage.TYPE_BYTE_GRAY, out.getType());
        assertTrue(Math.abs(out.getRaster().getSample(100, 100, 0) - 128) <= 1);
    }

    @Test
    void colourPalettePageBecomesRgb() {
        BufferedImage indexed = new BufferedImage(60, 90, BufferedImage.TYPE_BYTE_INDEXED);
        assertEquals(BufferedImage.TYPE_INT_RGB, PageResize.toHeight(indexed, 45).getType());
    }

    @Test
    void colourIsPreserved() {
        BufferedImage out = PageResize.toHeight(filled(600, 900, BufferedImage.TYPE_3BYTE_BGR, 0xff3060c0), 400);
        assertEquals(0x3060c0, out.getRGB(50, 50) & 0xffffff);
    }

    @Test
    void transparencyIsKept() {
        BufferedImage out = PageResize.toHeight(filled(600, 900, BufferedImage.TYPE_INT_ARGB, 0x00000000), 400);
        assertTrue(out.getColorModel().hasAlpha());
        assertEquals(0, out.getRGB(50, 50) >>> 24);
    }

    @Test
    void veryLargeReductionAveragesFineDetail() {
        // One-pixel black and white stripes must come out mid-grey, not all black or all white.
        BufferedImage stripes = new BufferedImage(800, 3200, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 3200; y++) {
            for (int x = 0; x < 800; x++) stripes.setRGB(x, y, y % 2 == 0 ? 0xffffffff : 0xff000000);
        }
        BufferedImage out = PageResize.toHeight(stripes, 400);
        assertEquals(400, out.getHeight());
        assertEquals(100, out.getWidth());
        int level = out.getRGB(50, 200) & 0xff;
        assertTrue(level > 90 && level < 165, "stripes aliased to " + level);
    }

    @Test
    void extremelyNarrowPageKeepsAtLeastOnePixelOfWidth() {
        BufferedImage out = PageResize.toHeight(filled(1, 4000, BufferedImage.TYPE_INT_RGB, 0xff808080), 400);
        assertEquals(400, out.getHeight());
        assertEquals(1, out.getWidth());
    }
}
