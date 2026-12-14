package mangapagessplitter.image;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PageEncoderTest {

    @TempDir
    Path dir;

    /** Noise compresses badly, so the quality setting shows clearly in the file size. */
    private static BufferedImage noise(int w, int h) {
        Random random = new Random(42);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) img.setRGB(x, y, random.nextInt(0x1000000));
        }
        return img;
    }

    @Test
    void pngIsConvertedOnlyWhenAsked() {
        assertEquals("jpg", PageEncoder.outputExtension("png", true));
        assertEquals("jpg", PageEncoder.outputExtension("PNG", true));
        assertEquals("png", PageEncoder.outputExtension("PNG", false));
        assertEquals("jpeg", PageEncoder.outputExtension("JPEG", true));
        assertEquals("gif", PageEncoder.outputExtension("gif", true));
    }

    @Test
    void lowerQualityGivesASmallerJpeg() throws IOException {
        BufferedImage img = noise(200, 300);
        Path high = dir.resolve("high.jpg");
        Path low = dir.resolve("low.jpg");
        PageEncoder.write(img, "jpg", 95, high);
        PageEncoder.write(img, "jpeg", 50, low);
        assertTrue(Files.size(low) < Files.size(high), Files.size(low) + " vs " + Files.size(high));
        BufferedImage back = ImageIO.read(low.toFile());
        assertEquals(200, back.getWidth());
        assertEquals(300, back.getHeight());
    }

    @Test
    void writingReplacesALongerExistingFile() throws IOException {
        Path file = dir.resolve("page.jpg");
        PageEncoder.write(noise(200, 300), "jpg", 95, file);
        long big = Files.size(file);
        PageEncoder.write(new BufferedImage(20, 30, BufferedImage.TYPE_INT_RGB), "jpg", 50, file);
        assertTrue(Files.size(file) < big);
        assertEquals(20, ImageIO.read(file.toFile()).getWidth());
    }

    @Test
    void transparentAreasBecomeWhiteInAJpeg() throws IOException {
        BufferedImage img = new BufferedImage(40, 60, BufferedImage.TYPE_INT_ARGB);
        Path file = dir.resolve("page.jpg");
        PageEncoder.write(img, "jpg", 90, file);
        BufferedImage back = ImageIO.read(file.toFile());
        int rgb = back.getRGB(20, 30);
        assertTrue((rgb & 0xff) > 250 && ((rgb >> 8) & 0xff) > 250 && ((rgb >> 16) & 0xff) > 250,
                "expected white, got " + Integer.toHexString(rgb));
    }

    @Test
    void grayscaleJpegStaysGrayscale() throws IOException {
        BufferedImage gray = new BufferedImage(40, 60, BufferedImage.TYPE_BYTE_GRAY);
        Path file = dir.resolve("page.jpg");
        PageEncoder.write(gray, "jpg", 90, file);
        assertEquals(BufferedImage.TYPE_BYTE_GRAY, ImageIO.read(file.toFile()).getType());
    }

    @Test
    void grayPalettePageBecomesASingleChannelJpeg() throws IOException {
        Path file = dir.resolve("page.jpg");
        PageEncoder.write(GrayPagesTest.grayPalettePage(64, 64), "jpg", 90, file);
        assertEquals(BufferedImage.TYPE_BYTE_GRAY, ImageIO.read(file.toFile()).getType());
    }

    @Test
    void grayPageUnpackedToArgbStillBecomesASingleChannelJpegOnWhite() throws IOException {
        BufferedImage argb = new BufferedImage(40, 60, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 60; y++) {
            for (int x = 0; x < 40; x++) argb.setRGB(x, y, x < 20 ? 0x00000000 : 0xff404040);
        }
        Path file = dir.resolve("page.jpg");
        PageEncoder.write(argb, "jpg", 95, file);
        BufferedImage back = ImageIO.read(file.toFile());
        assertEquals(BufferedImage.TYPE_BYTE_GRAY, back.getType());
        assertTrue(back.getRaster().getSample(5, 30, 0) > 245, "transparent side must be white");
        assertTrue(Math.abs(back.getRaster().getSample(35, 30, 0) - 0x40) <= 6, "gray side changed");
    }

    @Test
    void colourPageWithTransparencyStaysColour() throws IOException {
        BufferedImage argb = new BufferedImage(40, 60, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 60; y++) {
            for (int x = 0; x < 40; x++) argb.setRGB(x, y, 0xffff0000);
        }
        Path file = dir.resolve("page.jpg");
        PageEncoder.write(argb, "jpg", 95, file);
        assertEquals(3, ImageIO.read(file.toFile()).getColorModel().getNumColorComponents());
    }

    @Test
    void pngIsWrittenLosslessly() throws IOException {
        BufferedImage img = noise(40, 60);
        Path file = dir.resolve("page.png");
        PageEncoder.write(img, "png", 50, file);
        assertEquals(img.getRGB(7, 9), ImageIO.read(file.toFile()).getRGB(7, 9));
    }

    @Test
    void formatWithoutEncoderFails() {
        Path file = dir.resolve("page.webp");
        IOException e = assertThrows(IOException.class,
                () -> PageEncoder.write(noise(4, 4), "webp", 90, file));
        assertTrue(e.getMessage().contains("webp"), e.getMessage());
        assertFalse(PageEncoder.isJpeg("webp"));
    }
}
