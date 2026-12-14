package mangapagessplitter.image;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class PageMetadataTest {

    @TempDir
    Path dir;

    /** JPEG bytes of {@code img} carrying an EXIF orientation tag, in either byte order. */
    public static byte[] jpegWithOrientation(BufferedImage img, int orientation, boolean bigEndian)
            throws IOException {
        ByteArrayOutputStream plain = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(img, "jpg", plain));
        byte[] jpeg = plain.toByteArray();
        byte[] tiff = bigEndian
                ? new byte[] {'M', 'M', 0, 42, 0, 0, 0, 8, 0, 1,
                              0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, (byte) orientation, 0, 0, 0, 0, 0, 0}
                : new byte[] {'I', 'I', 42, 0, 8, 0, 0, 0, 1, 0,
                              0x12, 0x01, 3, 0, 1, 0, 0, 0, (byte) orientation, 0, 0, 0, 0, 0, 0, 0};
        int length = 2 + 6 + tiff.length;
        // After the JFIF segment, which must stay first.
        int insertAt = 2;
        if ((jpeg[2] & 0xFF) == 0xFF && (jpeg[3] & 0xFF) == 0xE0) {
            insertAt = 4 + (((jpeg[4] & 0xFF) << 8) | (jpeg[5] & 0xFF));
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(jpeg, 0, insertAt);
        out.write(new byte[] {(byte) 0xFF, (byte) 0xE1, (byte) (length >> 8), (byte) length,
                              'E', 'x', 'i', 'f', 0, 0});
        out.write(tiff);
        out.write(jpeg, insertAt, jpeg.length - insertAt);
        return out.toByteArray();
    }

    /** Writes a GIF with the given number of frames. */
    public static void writeGif(Path file, int width, int height, int frames) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("gif").next();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(file.toFile())) {
            writer.setOutput(out);
            writer.prepareWriteSequence(null);
            for (int f = 0; f < frames; f++) {
                BufferedImage frame = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                frame.setRGB(f, f, 0xffffff);
                writer.writeToSequence(new IIOImage(frame, null, null), null);
            }
            writer.endWriteSequence();
        } finally {
            writer.dispose();
        }
    }

    @Test
    void orientationIsReadInBothByteOrders() throws IOException {
        BufferedImage img = new BufferedImage(20, 30, BufferedImage.TYPE_INT_RGB);
        assertEquals(6, orientationOf(jpegWithOrientation(img, 6, true)));
        assertEquals(8, orientationOf(jpegWithOrientation(img, 8, false)));
        Path file = dir.resolve("page.jpg");
        Files.write(file, jpegWithOrientation(img, 3, true));
        assertEquals(3, PageMetadata.exifOrientation(file));
        assertEquals(20, ImageIO.read(file.toFile()).getWidth(), "the tagged file must still decode");
    }

    @Test
    void filesWithoutUsableOrientationAreUpright() throws IOException {
        BufferedImage img = new BufferedImage(20, 30, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream plain = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", plain);
        assertEquals(1, orientationOf(plain.toByteArray()));
        assertEquals(1, orientationOf(jpegWithOrientation(img, 9, true)), "out of range");
        assertEquals(1, orientationOf(new byte[0]));
        assertEquals(1, orientationOf(new byte[] {'P', 'N', 'G', 0, 0, 0}));
        assertEquals(1, PageMetadata.exifOrientation(dir.resolve("missing.jpg")));
        // Truncated right inside the EXIF segment: must not throw.
        byte[] tagged = jpegWithOrientation(img, 6, true);
        // The EXIF segment ends at byte 56 (2 SOI + 18 JFIF + 36 APP1): any shorter file has no usable tag.
        for (int cut = 0; cut < 56; cut++) {
            assertEquals(1, orientationOf(java.util.Arrays.copyOf(tagged, cut)), "cut at " + cut);
        }
        assertEquals(6, orientationOf(java.util.Arrays.copyOf(tagged, 56)));
    }

    private static int orientationOf(byte[] jpeg) throws IOException {
        return PageMetadata.exifOrientation(new java.io.ByteArrayInputStream(jpeg));
    }

    /** Inserts {@code extra} right after the JFIF segment of a JPEG. */
    private static byte[] insertAfterJfif(byte[] jpeg, byte[] extra) {
        int at = 4 + (((jpeg[4] & 0xFF) << 8) | (jpeg[5] & 0xFF));
        byte[] out = new byte[jpeg.length + extra.length];
        System.arraycopy(jpeg, 0, out, 0, at);
        System.arraycopy(extra, 0, out, at, extra.length);
        System.arraycopy(jpeg, at, out, at + extra.length, jpeg.length - at);
        return out;
    }

    @Test
    void orientationIsFoundBehindLargeMetadataSegments() throws IOException {
        BufferedImage img = new BufferedImage(20, 30, BufferedImage.TYPE_INT_RGB);
        // Six maximum-size APP2 segments (an embedded colour profile, say): about 393 KB of headers.
        ByteArrayOutputStream big = new ByteArrayOutputStream();
        for (int i = 0; i < 6; i++) {
            big.write(new byte[] {(byte) 0xFF, (byte) 0xE2, (byte) 0xFF, (byte) 0xFF});
            big.write(new byte[0xFFFF - 2]);
        }
        byte[] jpeg = insertAfterJfif(jpegWithOrientation(img, 6, true), big.toByteArray());
        assertEquals(6, orientationOf(jpeg));
        Path file = dir.resolve("big-header.jpg");
        Files.write(file, jpeg);
        assertEquals(6, PageMetadata.exifOrientation(file));
    }

    @Test
    void orientationIsFoundBehindFillBytes() throws IOException {
        BufferedImage img = new BufferedImage(20, 30, BufferedImage.TYPE_INT_RGB);
        byte[] jpeg = insertAfterJfif(jpegWithOrientation(img, 8, false),
                new byte[] {(byte) 0xFF, (byte) 0xFF, (byte) 0xFF});
        assertEquals(8, orientationOf(jpeg));
    }

    /** PNG bytes of {@code frame} declared as an animation (acTL chunk before the image data). */
    public static byte[] withAnimationChunk(BufferedImage frame) throws IOException {
        ByteArrayOutputStream plain = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(frame, "png", plain));
        byte[] png = plain.toByteArray();
        byte[] body = {'a', 'c', 'T', 'L', 0, 0, 0, 2, 0, 0, 0, 0};
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(body);
        int at = 8 + 4 + 4 + 13 + 4;                    // signature, then the whole IHDR chunk
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(png, 0, at);
        out.write(new byte[] {0, 0, 0, 8});
        out.write(body);
        long sum = crc.getValue();
        out.write(new byte[] {(byte) (sum >> 24), (byte) (sum >> 16), (byte) (sum >> 8), (byte) sum});
        out.write(png, at, png.length - at);
        return out.toByteArray();
    }

    @Test
    void animatedPngIsToldFromAStillOne() throws IOException {
        BufferedImage frame = new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB);
        Path animated = dir.resolve("animated.png");
        Path still = dir.resolve("still.png");
        Files.write(animated, withAnimationChunk(frame));
        assertTrue(ImageIO.write(frame, "png", still.toFile()));
        assertEquals(10, ImageIO.read(animated.toFile()).getWidth(), "the animated file must still decode");
        assertTrue(PageMetadata.isAnimated(animated));
        assertFalse(PageMetadata.isAnimated(still));
        assertFalse(PageMetadata.isAnimatedPng(dir.resolve("missing.png")));
        Path truncated = dir.resolve("truncated.png");
        Files.write(truncated, java.util.Arrays.copyOf(Files.readAllBytes(still), 20));
        assertFalse(PageMetadata.isAnimated(truncated));
        Path jpeg = dir.resolve("page.jpg");
        assertTrue(ImageIO.write(frame, "jpg", jpeg.toFile()));
        assertFalse(PageMetadata.isAnimated(jpeg));
    }

    @Test
    void animatedGifIsToldFromAStillOne() throws IOException {
        Path animated = dir.resolve("animated.gif");
        Path still = dir.resolve("still.gif");
        writeGif(animated, 10, 10, 3);
        writeGif(still, 10, 10, 1);
        assertTrue(PageMetadata.isAnimated(animated));
        assertFalse(PageMetadata.isAnimated(still));
        assertFalse(PageMetadata.isAnimatedGif(dir.resolve("missing.gif")));
        Files.delete(animated);   // the file must not be left open
    }
}
