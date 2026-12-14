package mangapagessplitter;

import mangapagessplitter.BatchProcessorTest.FakeListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The resize step and the PNG to JPEG conversion, seen through whole batch runs. */
class BatchProcessorResizeTest {

    @TempDir
    Path root;

    private BatchOptions.Builder options() {
        return BatchOptions.builder()
                .rootFolder(root.toString())
                .splitMode(SplitMode.NEVER)
                .outputFormat(OutputFormat.CBZ);
    }

    private Path page(String volume, String name, int width, int height) throws IOException {
        Path dir = Files.createDirectories(root.resolve(volume));
        Path file = dir.resolve(name);
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) img.setRGB(x, y, 0xffffffff);
        }
        String format = name.substring(name.lastIndexOf('.') + 1);
        assertTrue(ImageIO.write(img, format, file.toFile()));
        return file;
    }

    private static List<String> entries(Path zip) throws IOException {
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            return zf.stream().map(ZipEntry::getName).sorted().toList();
        }
    }

    private static BufferedImage image(Path zip, String entry) throws IOException {
        try (ZipFile zf = new ZipFile(zip.toFile()); InputStream in = zf.getInputStream(zf.getEntry(entry))) {
            return ImageIO.read(in);
        }
    }

    private static byte[] bytes(Path zip, String entry) throws IOException {
        try (ZipFile zf = new ZipFile(zip.toFile()); InputStream in = zf.getInputStream(zf.getEntry(entry))) {
            return in.readAllBytes();
        }
    }

    @Test
    void tallPagesAreShrunkAndSmallOnesAreCopiedByteForByte() throws IOException {
        page("book", "001.png", 1400, 2000);
        Path small = page("book", "002.png", 350, 500);
        FakeListener listener = new FakeListener();

        BatchResult r = BatchProcessor.run(options().resizeHeight(1000).build(), listener);

        assertTrue(r.isCleanSuccess(), r.summary());
        Path cbz = root.resolve("book.cbz");
        assertEquals(List.of("001.png", "002.png"), entries(cbz));
        BufferedImage first = image(cbz, "001.png");
        assertEquals(1000, first.getHeight());
        assertEquals(700, first.getWidth());
        assertArrayEquals(Files.readAllBytes(small), bytes(cbz, "002.png"), "small page must not be re-encoded");
        assertTrue(listener.log.stream().anyMatch(l -> l.startsWith("Resized 1 of 2 pages to 1000 px high")),
                String.join("\n", listener.log));
    }

    @Test
    void withoutResizingPagesAreCopiedByteForByteAndNothingIsReported() throws IOException {
        Path big = page("book", "001.jpg", 1400, 2000);
        FakeListener listener = new FakeListener();

        BatchResult r = BatchProcessor.run(options().build(), listener);

        assertTrue(r.isCleanSuccess(), r.summary());
        assertArrayEquals(Files.readAllBytes(big), bytes(root.resolve("book.cbz"), "001.jpg"));
        assertFalse(listener.log.stream().anyMatch(l -> l.contains("Resized")));
    }

    @Test
    void bothHalvesOfASplitSpreadGetTheTargetHeight() throws IOException {
        page("book", "001.jpg", 2800, 2000);

        BatchResult r = BatchProcessor.run(
                options().splitMode(SplitMode.ALL).resizeHeight(1000).build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        Path cbz = root.resolve("book.cbz");
        assertEquals(List.of("001.jpg", "002.jpg"), entries(cbz));
        for (String entry : entries(cbz)) {
            BufferedImage half = image(cbz, entry);
            assertEquals(1000, half.getHeight(), entry);
            assertEquals(700, half.getWidth(), entry);
        }
    }

    @Test
    void unsplitSpreadKeepsItsRatioAtTheTargetHeight() throws IOException {
        page("book", "001.jpg", 2800, 2000);

        BatchResult r = BatchProcessor.run(options().resizeHeight(1000).build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        BufferedImage spread = image(root.resolve("book.cbz"), "001.jpg");
        assertEquals(1000, spread.getHeight());
        assertEquals(1400, spread.getWidth());
    }

    @Test
    void rotatedWidePageIsResizedAfterRotation() throws IOException {
        page("book", "001.jpg", 3000, 1500);

        BatchResult r = BatchProcessor.run(
                options().rotateWideImages(true).resizeHeight(1000).build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        BufferedImage rotated = image(root.resolve("book.cbz"), "001.jpg");
        assertEquals(1000, rotated.getHeight());
        assertEquals(500, rotated.getWidth());
    }

    @Test
    void pngPagesBecomeJpegWhenConversionIsOnEvenWithoutResizing() throws IOException {
        page("book", "001.png", 350, 500);
        Path jpeg = page("book", "002.jpg", 350, 500);
        FakeListener listener = new FakeListener();

        BatchResult r = BatchProcessor.run(options().convertPngToJpeg(true).build(), listener);

        assertTrue(r.isCleanSuccess(), r.summary());
        Path cbz = root.resolve("book.cbz");
        assertEquals(List.of("001.jpg", "002.jpg"), entries(cbz));
        byte[] converted = bytes(cbz, "001.jpg");
        assertEquals((byte) 0xFF, converted[0]);
        assertEquals((byte) 0xD8, converted[1]);
        assertArrayEquals(Files.readAllBytes(jpeg), bytes(cbz, "002.jpg"), "JPEG page must not be re-encoded");
        assertTrue(listener.log.stream().anyMatch(l -> l.matches("pages \\d+\\.\\d MB -> \\d+\\.\\d MB.*")),
                String.join("\n", listener.log));
    }

    @Test
    void conversionAndResizingCombine() throws IOException {
        page("book", "001.png", 1400, 2000);

        BatchResult r = BatchProcessor.run(
                options().convertPngToJpeg(true).resizeHeight(1000).jpegQuality(60).build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        Path cbz = root.resolve("book.cbz");
        assertEquals(List.of("001.jpg"), entries(cbz));
        assertEquals(1000, image(cbz, "001.jpg").getHeight());
    }

    @Test
    void pagesExcludedFromSplittingAreStillResized() throws IOException {
        page("book", "001.jpg", 2800, 2000);
        page("book", "002.jpg", 2800, 2000);

        BatchResult r = BatchProcessor.run(
                options().splitMode(SplitMode.ALL).skipImagesFromStart(1).resizeHeight(1000).build(),
                new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        Path cbz = root.resolve("book.cbz");
        assertEquals(List.of("001.jpg", "002.jpg", "003.jpg"), entries(cbz));
        BufferedImage cover = image(cbz, "001.jpg");
        assertEquals(1000, cover.getHeight());
        assertEquals(1400, cover.getWidth());
        assertEquals(700, image(cbz, "002.jpg").getWidth());
    }

    @Test
    void grayPalettePngShrinksAndStaysSingleChannel() throws IOException {
        Path dir = Files.createDirectories(root.resolve("book"));
        Path source = dir.resolve("001.png");
        byte[] levels = new byte[16];
        for (int i = 0; i < 16; i++) levels[i] = (byte) (i * 17);
        BufferedImage img = new BufferedImage(1400, 2000, BufferedImage.TYPE_BYTE_BINARY,
                new java.awt.image.IndexColorModel(4, 16, levels, levels, levels));
        java.util.Random random = new java.util.Random(7);
        for (int y = 0; y < 2000; y++) {
            for (int x = 0; x < 1400; x++) img.getRaster().setSample(x, y, 0, random.nextInt(16));
        }
        assertTrue(ImageIO.write(img, "png", source.toFile()));

        BatchResult r = BatchProcessor.run(options().resizeHeight(1000).build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        Path cbz = root.resolve("book.cbz");
        BufferedImage out = image(cbz, "001.png");
        assertEquals(1000, out.getHeight());
        assertEquals(1, out.getColorModel().getNumColorComponents(), "page must stay grayscale");
        assertTrue(bytes(cbz, "001.png").length < Files.size(source),
                bytes(cbz, "001.png").length + " vs " + Files.size(source));
    }

    @Test
    void bmpAndGifPagesAreResizedInTheirOwnFormat() throws IOException {
        page("book", "001.bmp", 700, 1000);
        page("book", "002.gif", 700, 1000);

        BatchResult r = BatchProcessor.run(options().resizeHeight(500).build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        Path cbz = root.resolve("book.cbz");
        assertEquals(List.of("001.bmp", "002.gif"), entries(cbz));
        assertEquals('B', bytes(cbz, "001.bmp")[0]);
        assertEquals('G', bytes(cbz, "002.gif")[0]);
        assertEquals(500, image(cbz, "001.bmp").getHeight());
        assertEquals(500, image(cbz, "002.gif").getHeight());
        assertEquals(350, image(cbz, "002.gif").getWidth());
    }

    private Path noisyJpeg(String volume, String name, int width, int height, float quality) throws IOException {
        Path dir = Files.createDirectories(root.resolve(volume));
        Path file = dir.resolve(name);
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        java.util.Random random = new java.util.Random(3);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) img.setRGB(x, y, random.nextInt(0x1000000));
        }
        mangapagessplitter.image.PageEncoder.write(img, "jpg", Math.round(quality), file);
        return file;
    }

    @Test
    void jpegQualityReachesTheEncoder() throws IOException {
        noisyJpeg("book", "001.jpg", 700, 1000, 100);

        BatchProcessor.run(options().resizeHeight(500).jpegQuality(95).build(), new FakeListener());
        int high = bytes(root.resolve("book.cbz"), "001.jpg").length;
        Files.delete(root.resolve("book.cbz"));
        BatchProcessor.run(options().resizeHeight(500).jpegQuality(50).build(), new FakeListener());
        int low = bytes(root.resolve("book.cbz"), "001.jpg").length;

        assertTrue(low < high, low + " vs " + high);
    }

    @Test
    void pageThatWouldGrowIsKeptAsItIs() throws IOException {
        // A heavily compressed page barely above the target: fewer pixels at quality 100 is a bigger file.
        Path source = noisyJpeg("book", "001.jpg", 700, 1000, 50);
        FakeListener listener = new FakeListener();

        BatchResult r = BatchProcessor.run(options().resizeHeight(990).jpegQuality(100).build(), listener);

        assertTrue(r.isCleanSuccess(), r.summary());
        assertArrayEquals(Files.readAllBytes(source), bytes(root.resolve("book.cbz"), "001.jpg"));
        assertTrue(listener.log.stream().anyMatch(l -> l.startsWith(
                "Resized 0 of 1 pages to 990 px high (1 left as they were")), String.join("\n", listener.log));
    }

    @Test
    void pageThatWouldGrowIsStillRewrittenWhenAnotherStepTouchedIt() throws IOException {
        noisyJpeg("book", "001.jpg", 700, 1000, 50);

        BatchResult r = BatchProcessor.run(
                options().crop(0, 0, 4, 0).resizeHeight(990).jpegQuality(100).build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertEquals(990, image(root.resolve("book.cbz"), "001.jpg").getHeight());
    }

    @Test
    void splitHalvesOfAPngAreConvertedToJpeg() throws IOException {
        page("book", "001.png", 1400, 1000);

        BatchResult r = BatchProcessor.run(
                options().splitMode(SplitMode.ALL).convertPngToJpeg(true).build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        Path cbz = root.resolve("book.cbz");
        assertEquals(List.of("001.jpg", "002.jpg"), entries(cbz));
        assertEquals((byte) 0xFF, bytes(cbz, "002.jpg")[0]);
        assertEquals(700, image(cbz, "002.jpg").getWidth());
    }

    @Test
    void tallAnimatedGifKeepsItsFramesAndIsReported() throws IOException {
        Path dir = Files.createDirectories(root.resolve("book"));
        Path animated = dir.resolve("001.gif");
        mangapagessplitter.image.PageMetadataTest.writeGif(animated, 700, 1000, 3);
        Path still = dir.resolve("002.gif");
        mangapagessplitter.image.PageMetadataTest.writeGif(still, 700, 1000, 1);

        BatchResult r = BatchProcessor.run(options().resizeHeight(500).build(), new FakeListener());

        Path cbz = root.resolve("book.cbz");
        assertArrayEquals(Files.readAllBytes(animated), bytes(cbz, "001.gif"));
        assertEquals(500, image(cbz, "002.gif").getHeight());
        assertTrue(r.warnings.stream().anyMatch(w -> w.contains("Animated page not resized") && w.contains("001.gif")),
                r.warnings.toString());
    }

    @Test
    void tallAnimatedPngKeepsItsFramesAndIsReported() throws IOException {
        Path dir = Files.createDirectories(root.resolve("book"));
        Path animated = dir.resolve("001.png");
        BufferedImage frame = new BufferedImage(700, 1000, BufferedImage.TYPE_INT_RGB);
        Files.write(animated, mangapagessplitter.image.PageMetadataTest.withAnimationChunk(frame));

        BatchResult r = BatchProcessor.run(options().resizeHeight(500).build(), new FakeListener());

        assertArrayEquals(Files.readAllBytes(animated), bytes(root.resolve("book.cbz"), "001.png"));
        assertTrue(r.warnings.stream().anyMatch(w -> w.contains("Animated page not resized") && w.contains("001.png")),
                r.warnings.toString());
    }

    @Test
    void animatedPngIsResizedWhenItIsConvertedToJpegAnyway() throws IOException {
        Path dir = Files.createDirectories(root.resolve("book"));
        BufferedImage frame = new BufferedImage(700, 1000, BufferedImage.TYPE_INT_RGB);
        Files.write(dir.resolve("001.png"), mangapagessplitter.image.PageMetadataTest.withAnimationChunk(frame));

        BatchResult r = BatchProcessor.run(
                options().resizeHeight(500).convertPngToJpeg(true).build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        Path cbz = root.resolve("book.cbz");
        assertEquals(List.of("001.jpg"), entries(cbz));
        assertEquals(500, image(cbz, "001.jpg").getHeight());
        assertTrue(r.warnings.isEmpty(), r.warnings.toString());
    }

    @Test
    void jpegWithExifOrientationIsResizedTheWayItIsDisplayed() throws IOException {
        // Stored 2000x1400 with "rotate 90 degrees clockwise": displayed as a 1400x2000 portrait page.
        BufferedImage stored = new BufferedImage(2000, 1400, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 1400; y++) {
            for (int x = 0; x < 2000; x++) stored.setRGB(x, y, y < 700 ? 0xffffffff : 0xff000000);
        }
        Path dir = Files.createDirectories(root.resolve("book"));
        Files.write(dir.resolve("001.jpg"),
                mangapagessplitter.image.PageMetadataTest.jpegWithOrientation(stored, 6, true));

        BatchResult r = BatchProcessor.run(options().resizeHeight(1000).build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        Path cbz = root.resolve("book.cbz");
        BufferedImage out = image(cbz, "001.jpg");
        assertEquals(1000, out.getHeight());
        assertEquals(700, out.getWidth());
        // The stored top half (white) is the displayed right half.
        assertTrue((out.getRGB(600, 500) & 0xff) > 200, "right side must be white");
        assertTrue((out.getRGB(100, 500) & 0xff) < 50, "left side must be black");
        assertEquals(1, mangapagessplitter.image.PageMetadata.exifOrientation(bytesToFile(cbz, "001.jpg")));
    }

    @Test
    void jpegWithExifOrientationAlreadySmallEnoughAsDisplayedIsUntouched() throws IOException {
        // Stored 600x1400 (taller than the target) but displayed as 1400x600.
        BufferedImage stored = new BufferedImage(600, 1400, BufferedImage.TYPE_INT_RGB);
        Path dir = Files.createDirectories(root.resolve("book"));
        Path source = dir.resolve("001.jpg");
        Files.write(source, mangapagessplitter.image.PageMetadataTest.jpegWithOrientation(stored, 8, false));

        BatchResult r = BatchProcessor.run(options().resizeHeight(1000).build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertArrayEquals(Files.readAllBytes(source), bytes(root.resolve("book.cbz"), "001.jpg"));
    }

    private Path bytesToFile(Path zip, String entry) throws IOException {
        Path file = root.resolve("extracted-" + entry);
        Files.write(file, bytes(zip, entry));
        return file;
    }

    @Test
    void grayPngWithTransparencyResizedAndConvertedIsASingleChannelJpeg() throws IOException {
        Path dir = Files.createDirectories(root.resolve("book"));
        java.awt.image.ComponentColorModel model = new java.awt.image.ComponentColorModel(
                java.awt.color.ColorSpace.getInstance(java.awt.color.ColorSpace.CS_GRAY), true, false,
                java.awt.Transparency.TRANSLUCENT, java.awt.image.DataBuffer.TYPE_BYTE);
        java.awt.image.WritableRaster raster = model.createCompatibleWritableRaster(700, 1000);
        for (int y = 0; y < 1000; y++) {
            for (int x = 0; x < 700; x++) {
                raster.setSample(x, y, 0, 64);
                raster.setSample(x, y, 1, x < 350 ? 0 : 255);
            }
        }
        assertTrue(ImageIO.write(new BufferedImage(model, raster, false, null), "png",
                dir.resolve("001.png").toFile()));

        BatchResult r = BatchProcessor.run(
                options().resizeHeight(500).convertPngToJpeg(true).jpegQuality(95).build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        BufferedImage out = image(root.resolve("book.cbz"), "001.jpg");
        assertEquals(BufferedImage.TYPE_BYTE_GRAY, out.getType());
        assertEquals(500, out.getHeight());
        assertTrue(out.getRaster().getSample(50, 250, 0) > 245, "transparent side must be white");
        assertTrue(Math.abs(out.getRaster().getSample(300, 250, 0) - 64) <= 6, "shade changed");
    }

    @Test
    void cropTooLargeForThePageStillLetsTheSmallerOriginalWin() throws IOException {
        Path source = noisyJpeg("book", "001.jpg", 700, 1000, 50);
        FakeListener listener = new FakeListener();

        BatchResult r = BatchProcessor.run(
                options().crop(800, 0, 0, 0).resizeHeight(990).jpegQuality(100).build(), listener);

        assertTrue(r.isCleanSuccess(), r.summary());
        assertArrayEquals(Files.readAllBytes(source), bytes(root.resolve("book.cbz"), "001.jpg"));
    }

    @Test
    void sizeReportStatesTheChange() {
        assertEquals("Resized 3 of 4 pages to 1680 px high; pages 10.0 MB -> 4.0 MB (-60%)",
                BatchProcessor.sizeReport(1680, 3, 0, 4, 10L << 20, 4L << 20));
        assertEquals("Resized 2 of 4 pages to 1680 px high (1 left as they were: resizing would have"
                + " made them larger); pages 10.0 MB -> 4.0 MB (-60%)",
                BatchProcessor.sizeReport(1680, 2, 1, 4, 10L << 20, 4L << 20));
        assertEquals("pages 1.0 MB -> 1.5 MB (+50%)",
                BatchProcessor.sizeReport(0, 0, 0, 4, 1L << 20, 3L << 19));
        assertEquals("pages 0.0 MB -> 0.0 MB", BatchProcessor.sizeReport(0, 0, 0, 0, 0, 0));
    }
}
