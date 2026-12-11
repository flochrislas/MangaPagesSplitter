package mangapagessplitter;

import mangapagessplitter.archive.ExternalTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * File-safety tests for the batch engine. Every case runs against a throwaway
 * directory with tiny generated PNGs, in "no split" mode so only discovery,
 * extraction, publication and cleanup are exercised.
 */
class BatchProcessorTest {

    @TempDir
    Path root;

    // ---- happy paths ----------------------------------------------------------

    @Test
    void folderIsPackagedIntoCbzAndKeptWhenKeepingOriginals() throws IOException {
        Path book = folderWithPages("book", 2);
        BatchOptions.Builder o = options();

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertEquals(1, r.outputs.size());
        assertZipEntries(root.resolve("book.cbz"), "001.png", "002.png");
        assertTrue(Files.isRegularFile(book.resolve("001.png")), "original page kept");
        assertNoLeftovers();
    }

    @Test
    void folderIsDeletedOnlyAfterCbzIsPublished() throws IOException {
        Path book = folderWithPages("book", 2);
        BatchOptions.Builder o = options();
        o.deleteOriginals(true);

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertZipEntries(root.resolve("book.cbz"), "001.png", "002.png");
        assertFalse(Files.exists(book), "source folder removed after publication");
        assertNoLeftovers();
    }

    @Test
    void archiveIsExtractedProcessedAndDeletedOnlyOnSuccess() throws IOException {
        Path zip = zipWithPages("book.zip", "001.png", "002.png");
        BatchOptions.Builder o = options();
        o.deleteOriginals(true);

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertZipEntries(root.resolve("book.cbz"), "001.png", "002.png");
        assertFalse(Files.exists(zip), "original archive removed after publication");
        assertFalse(Files.exists(root.resolve("book")), "no extraction folder left next to the archive");
        assertNoLeftovers();
    }

    @Test
    void newFolderOutputNameIsPublishedWithoutTempLeftovers() throws IOException {
        Path book = folderWithPages("book", 1);
        BatchOptions.Builder o = options();
        o.outputFormat(OutputFormat.FOLDER);
        o.useCustomTitle(true);
        o.customTitle("Renamed");

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertTrue(Files.isRegularFile(root.resolve("Renamed").resolve("001.png")));
        assertTrue(Files.isRegularFile(book.resolve("001.png")), "source kept");
        assertNoLeftovers();
    }

    @Test
    void sameNameFolderOutputKeepsOriginalAsBackup() throws IOException {
        folderWithPages("book", 1);
        BatchOptions.Builder o = options();
        o.outputFormat(OutputFormat.FOLDER);

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertTrue(Files.isRegularFile(root.resolve("book").resolve("001.png")), "output in place");
        assertTrue(Files.isRegularFile(root.resolve("book_original").resolve("001.png")), "original preserved");
        assertNoLeftovers();
    }

    // ---- data loss cases reproduced from the Codex review ---------------------------

    @Test
    void archiveThatFailsToExtractIsNeverDeleted() throws IOException {
        Path evil = root.resolve("evil.zip");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("../escaped.png", pngBytes());
        writeZip(evil, entries);
        byte[] before = Files.readAllBytes(evil);
        BatchOptions.Builder o = options();
        o.deleteOriginals(true);

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertFalse(r.isCleanSuccess());
        assertTrue(r.outputs.isEmpty());
        assertArrayEquals(before, Files.readAllBytes(evil), "failed archive untouched");
        assertFalse(Files.exists(root.getParent().resolve("escaped.png")));
        assertNoLeftovers();
    }

    @Test
    void cancellationAfterExtractionKeepsOriginalArchive() throws IOException {
        Path zip = zipWithPages("book.zip", "001.png");
        BatchOptions.Builder o = options();
        o.deleteOriginals(true);
        FakeListener listener = new FakeListener();
        listener.cancelWhenLogContains("Processing 1 folder");

        BatchResult r = BatchProcessor.run(o.build(), listener);

        assertTrue(r.cancelled);
        assertTrue(Files.isRegularFile(zip), "cancelled run must not delete inputs");
        assertFalse(Files.exists(root.resolve("book.cbz")));
        assertNoLeftovers();
    }

    @Test
    void cancellationDuringPageProcessingDeletesNothingAndLeavesNoOutput() throws IOException {
        Path book = folderWithPages("book", 3);
        Path zip = zipWithPages("other.zip", "001.png");
        BatchOptions.Builder o = options();
        o.deleteOriginals(true);
        FakeListener listener = new FakeListener();
        listener.cancelWhenLogContains("Page 001.png");   // first page of the first volume

        BatchResult r = BatchProcessor.run(o.build(), listener);

        assertTrue(r.cancelled);
        assertTrue(r.failures.isEmpty(), "a cancelled job is not an error: " + r.failures);
        assertTrue(r.outputs.isEmpty());
        assertTrue(Files.isRegularFile(book.resolve("003.png")), "folder kept");
        assertTrue(Files.isRegularFile(zip), "archive kept");
        assertFalse(Files.exists(root.resolve("book.cbz")));
        assertFalse(Files.exists(root.resolve("other.cbz")));
        assertNoLeftovers();
    }

    @Test
    void existingFolderNamedLikeAnArchiveIsNotOverwrittenOrDeleted() throws IOException {
        Path book = folderWithPages("book", 1);
        Files.write(book.resolve("notes.txt"), "keep me".getBytes(StandardCharsets.UTF_8));
        byte[] originalPage = Files.readAllBytes(book.resolve("001.png"));
        zipWithPages("book.zip", "001.png", "002.png");   // different content, same basename
        BatchOptions.Builder o = options();

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertTrue(Files.isRegularFile(book.resolve("notes.txt")), "unrelated file survived");
        assertArrayEquals(originalPage, Files.readAllBytes(book.resolve("001.png")), "folder page not overwritten by extraction");
        assertEquals(2, r.outputs.size(), "both the folder and the archive produced an output");
        assertTrue(Files.isRegularFile(root.resolve("book.cbz")));
        assertTrue(Files.isRegularFile(root.resolve("book (2).cbz")), "colliding output name disambiguated");
        assertNoLeftovers();
    }

    @Test
    void dotDotCustomTitleIsRejectedWithoutDeletingAnything() throws IOException {
        Path parent = root.getParent();
        Path sibling = parent.resolve("unrelated-" + root.getFileName() + ".txt");
        Files.write(sibling, "x".getBytes(StandardCharsets.UTF_8));
        try {
            Path book = folderWithPages("book", 1);
            BatchOptions.Builder o = options();
            o.outputFormat(OutputFormat.FOLDER);
            o.deleteOriginals(true);
            o.useCustomTitle(true);
            o.customTitle("..");

            BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

            assertFalse(r.isCleanSuccess());
            assertTrue(r.outputs.isEmpty());
            assertTrue(Files.isRegularFile(sibling), "file outside the root untouched");
            assertTrue(Files.isRegularFile(book.resolve("001.png")), "source kept because the job failed");
            assertNoLeftovers();
        } finally {
            Files.deleteIfExists(sibling);
        }
    }

    @Test
    void sameNameZipOutputReplacesOwnSourceOnlyAfterVerification() throws IOException {
        Path zip = zipWithPages("book.zip", "b.png", "a.png");
        BatchOptions.Builder o = options();
        o.outputFormat(OutputFormat.ZIP);          // output path == input path
        o.deleteOriginals(true);

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertZipEntries(zip, "001.png", "002.png");   // the verified output now sits at the input path
        assertFalse(Files.exists(root.resolve("book_original.zip")));
        assertNoLeftovers();
    }

    @Test
    void sameNameZipOutputKeepsOwnSourceAsBackupWhenKeepingOriginals() throws IOException {
        Path zip = zipWithPages("book.zip", "b.png", "a.png");
        byte[] before = Files.readAllBytes(zip);
        BatchOptions.Builder o = options();
        o.outputFormat(OutputFormat.ZIP);

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertZipEntries(zip, "001.png", "002.png");
        assertArrayEquals(before, Files.readAllBytes(root.resolve("book_original.zip")), "original bytes preserved");
        assertNoLeftovers();
    }

    @Test
    void destinationThatIsAnotherInputFolderIsRefusedNotMoved() throws IOException {
        Path book = folderWithPages("book", 1);
        Path other = Files.createDirectories(root.resolve("Other"));
        Files.write(other.resolve("keep.txt"), "x".getBytes(StandardCharsets.UTF_8));
        BatchOptions.Builder o = options();
        o.outputFormat(OutputFormat.FOLDER);
        o.deleteOriginals(true);
        o.useCustomTitle(true);
        o.customTitle("Other");

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertFalse(r.isCleanSuccess(), "publishing over another input must fail");
        assertTrue(Files.isRegularFile(other.resolve("keep.txt")), "other folder untouched");
        assertFalse(Files.exists(root.resolve("Other_original")), "other folder not moved aside");
        assertTrue(Files.isRegularFile(book.resolve("001.png")), "source kept because the job failed");
        assertNoLeftovers();
    }

    @Test
    void existingUnrelatedFileAtDestinationIsBackedUpNotOverwritten() throws IOException {
        folderWithPages("book", 1);
        Path stale = root.resolve("book.cbz");
        Files.write(stale, "not a real archive".getBytes(StandardCharsets.UTF_8));
        BatchOptions.Builder o = options();   // cbz output, keep originals

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertZipEntries(root.resolve("book.cbz"), "001.png");
        assertArrayEquals("not a real archive".getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(root.resolve("book_original.cbz")), "previous file preserved as backup");
        assertNoLeftovers();
    }

    @Test
    void sameBasenameArchivesBothProduceOutputs() throws IOException {
        zipWithPages("book.zip", "001.png");
        zipWithPages("book.cbz", "001.png", "002.png");
        BatchOptions.Builder o = options();
        o.outputFormat(OutputFormat.FOLDER);

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertEquals(2, r.outputs.size());
        assertTrue(Files.isDirectory(root.resolve("book")));
        assertTrue(Files.isDirectory(root.resolve("book (2)")));
        assertNoLeftovers();
    }

    // ---- publication failure and late cancellation --------------------------------

    @Test
    void failedFinalMoveRestoresTheOriginalFolder() throws IOException {
        Path book = folderWithPages("book", 2);
        byte[] page = Files.readAllBytes(book.resolve("001.png"));
        BatchOptions.Builder o = options();
        o.outputFormat(OutputFormat.FOLDER);       // output path == source folder
        o.deleteOriginals(true);
        BatchProcessor.beforePublishHook = () -> { throw new IOException("disk full (injected)"); };
        try {
            BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

            assertFalse(r.isCleanSuccess());
            assertTrue(r.outputs.isEmpty());
            assertArrayEquals(page, Files.readAllBytes(book.resolve("001.png")), "original restored in place");
            assertTrue(Files.isRegularFile(book.resolve("002.png")));
            assertFalse(Files.exists(root.resolve("book_original")), "no stray backup left behind");
            assertNoLeftovers();
        } finally {
            BatchProcessor.beforePublishHook = null;
        }
    }

    @Test
    void failedFinalMoveRestoresTheOriginalArchive() throws IOException {
        Path zip = zipWithPages("book.zip", "001.png");
        byte[] before = Files.readAllBytes(zip);
        BatchOptions.Builder o = options();
        o.outputFormat(OutputFormat.ZIP);          // output path == input path
        o.deleteOriginals(true);
        BatchProcessor.beforePublishHook = () -> { throw new IOException("disk full (injected)"); };
        try {
            BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

            assertFalse(r.isCleanSuccess());
            assertArrayEquals(before, Files.readAllBytes(zip), "original archive restored in place");
            assertFalse(Files.exists(root.resolve("book_original.zip")));
            assertNoLeftovers();
        } finally {
            BatchProcessor.beforePublishHook = null;
        }
    }

    @Test
    void cancellationDuringCleanupStopsDeletingAndIsReported() throws IOException {
        Path a = folderWithPages("a-book", 1);
        Path b = folderWithPages("b-book", 1);
        Path zip = zipWithPages("c-book.zip", "001.png");
        BatchOptions.Builder o = options();
        o.deleteOriginals(true);
        FakeListener listener = new FakeListener();
        listener.cancelWhenLogContains("Cleaning up");

        BatchResult r = BatchProcessor.run(o.build(), listener);

        assertTrue(r.cancelled, "cancel during cleanup must be reported");
        assertEquals(3, r.outputs.size(), "outputs published before cleanup stay");
        assertTrue(r.deletedInputs.isEmpty(), "nothing deleted after the cancel: " + r.deletedInputs);
        assertTrue(Files.isDirectory(a) && Files.isDirectory(b) && Files.isRegularFile(zip));
        assertTrue(r.summary().contains("cancelled"), r.summary());
        assertNoLeftovers();
    }

    @Test
    void cancellationRightAfterReplacingAnOriginalReportsTheOutputAndTheDeletion() throws IOException {
        Path zip = zipWithPages("book.zip", "b.png", "a.png");
        BatchOptions.Builder o = options();
        o.outputFormat(OutputFormat.ZIP);          // output replaces its own source
        o.deleteOriginals(true);
        FakeListener listener = new FakeListener();
        listener.cancelWhenLogContains("Replaced original archive");

        BatchResult r = BatchProcessor.run(o.build(), listener);

        assertTrue(r.cancelled);
        assertEquals(1, r.outputs.size(), "the published output is reported");
        assertEquals(1, r.deletedInputs.size(), "the replaced original is reported as deleted");
        assertZipEntries(zip, "001.png", "002.png");
        assertTrue(r.summary().contains("1 output(s) created") && r.summary().contains("1 input(s) were deleted"),
                r.summary());
        assertTrue(listener.log.stream().noneMatch(m -> m.contains("No input files were deleted")),
                "log must not contradict the result: " + listener.log);
        assertNoLeftovers();
    }

    @Test
    void completedDeletionsAreReported() throws IOException {
        folderWithPages("book", 1);
        zipWithPages("other.zip", "001.png");
        BatchOptions.Builder o = options();
        o.deleteOriginals(true);

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertEquals(2, r.deletedInputs.size(), r.deletedInputs.toString());
    }

    // ---- honest reporting -------------------------------------------------------

    @Test
    void cbrFallsBackToCbzUnderTruthfulNameWhenNoRarToolIsInstalled() throws IOException {
        assumeTrue(ExternalTools.findRarCreator() == null, "a RAR tool is installed on this machine");
        folderWithPages("book", 1);
        BatchOptions.Builder o = options();
        o.outputFormat(OutputFormat.CBR);

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertEquals(1, r.warnings.size(), "format substitution is reported");
        assertZipEntries(root.resolve("book.cbz"), "001.png");
        assertFalse(Files.exists(root.resolve("book.cbr")), "no ZIP bytes under a .cbr name");
        assertNoLeftovers();
    }

    @Test
    void undecodablePageIsCopiedUnchangedAndReportedAsWarning() throws IOException {
        Path book = folderWithPages("book", 1);
        Files.write(book.resolve("002.png"), "this is not a png".getBytes(StandardCharsets.UTF_8));
        BatchOptions.Builder o = options();
        o.splitMode(SplitMode.ALL);   // ask for a transformation so the page cannot silently pass through

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertEquals(1, r.warnings.size(), r.warnings.toString());
        assertZipEntries(root.resolve("book.cbz"), "001.png", "002.png", "003.png");
        assertNoLeftovers();
    }

    // ---- page ordering and naming -----------------------------------------------

    @Test
    void pagesAreRenumberedInNaturalOrder() throws IOException {
        Path book = Files.createDirectories(root.resolve("book"));
        Files.write(book.resolve("1.png"), pngBytes(0xff0000));
        Files.write(book.resolve("2.png"), pngBytes(0x00ff00));
        Files.write(book.resolve("10.png"), pngBytes(0x0000ff));
        BatchOptions.Builder o = options();

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertZipEntries(root.resolve("book.cbz"), "001.png", "002.png", "003.png");
        assertEquals(0xff0000, colourOfEntry(root.resolve("book.cbz"), "001.png"));
        assertEquals(0x00ff00, colourOfEntry(root.resolve("book.cbz"), "002.png"));
        assertEquals(0x0000ff, colourOfEntry(root.resolve("book.cbz"), "003.png"), "10.png comes last");
    }

    @Test
    void duplicateNamesInSubFoldersNoLongerCollide() throws IOException {
        Path book = root.resolve("book");
        Files.createDirectories(book.resolve("ch1"));
        Files.createDirectories(book.resolve("ch2"));
        Files.write(book.resolve("ch1").resolve("001.png"), pngBytes(0x111111));
        Files.write(book.resolve("ch1").resolve("002.png"), pngBytes(0x222222));
        Files.write(book.resolve("ch2").resolve("001.png"), pngBytes(0x333333));
        BatchOptions.Builder o = options();

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertZipEntries(root.resolve("book.cbz"), "001.png", "002.png", "003.png");
        assertEquals(0x333333, colourOfEntry(root.resolve("book.cbz"), "003.png"));
    }

    @Test
    void splitSpreadTakesTwoConsecutiveNumbersInReadingOrder() throws IOException {
        Path book = Files.createDirectories(root.resolve("book"));
        // wide spread: left half green, right half red
        BufferedImage spread = new BufferedImage(80, 40, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 40; y++) for (int x = 0; x < 80; x++) spread.setRGB(x, y, x < 40 ? 0x00ff00 : 0xff0000);
        ImageIO.write(spread, "png", book.resolve("page05.png").toFile());
        Files.write(book.resolve("page06.png"), pngBytes(0x0000ff));
        BatchOptions.Builder o = options();
        o.splitMode(SplitMode.WIDE_ONLY);            // auto: only the wide image is split
        o.japaneseManga(true);   // right half first

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertZipEntries(root.resolve("book.cbz"), "001.png", "002.png", "003.png");
        assertEquals(0xff0000, colourOfEntry(root.resolve("book.cbz"), "001.png"), "right half first");
        assertEquals(0x00ff00, colourOfEntry(root.resolve("book.cbz"), "002.png"), "then left half");
        assertEquals(0x0000ff, colourOfEntry(root.resolve("book.cbz"), "003.png"));
    }

    @Test
    void flattenModeProcessesEachFolderOnlyOnce() throws IOException {
        Path series = Files.createDirectories(root.resolve("series"));
        Files.write(series.resolve("cover.png"), pngBytes(0x101010));
        Path chapter = Files.createDirectories(series.resolve("chapter"));
        Files.write(chapter.resolve("page.png"), pngBytes(0x202020));
        BatchOptions.Builder o = options();
        o.flattenDirectories(true);

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertEquals(2, r.outputs.size());
        assertZipEntries(root.resolve("series.cbz"), "001.png");
        assertZipEntries(root.resolve("series - chapter.cbz"), "001.png");
        assertEquals(0x101010, colourOfEntry(root.resolve("series.cbz"), "001.png"), "cover only in series.cbz");
    }

    // ---- selection of inputs ------------------------------------------------------

    @Test
    void discoverInputsListsFoldersAndArchivesOnly() throws IOException {
        folderWithPages("book", 1);
        zipWithPages("vol.cbz", "001.png");
        Files.write(root.resolve("notes.txt"), "x".getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(root.resolve(BatchProcessor.WORKSPACE_PREFIX + "stale"));

        List<String> names = BatchProcessor.discoverInputs(root).stream()
                .map(p -> p.getFileName().toString()).toList();

        assertEquals(List.of("book", "vol.cbz"), names);
    }

    @Test
    void onlySelectedInputsAreProcessed() throws IOException {
        folderWithPages("keep-folder", 1);
        folderWithPages("do-folder", 1);
        zipWithPages("keep-archive.zip", "001.png");
        zipWithPages("do-archive.zip", "001.png");
        BatchOptions.Builder o = options();
        o.selectedInputs(List.of("do-folder", "do-archive.zip"));
        FakeListener listener = new FakeListener();

        BatchResult r = BatchProcessor.run(o.build(), listener);

        assertTrue(r.isCleanSuccess(), r.summary());
        assertEquals(2, r.outputs.size());
        assertZipEntries(root.resolve("do-folder.cbz"), "001.png");
        assertZipEntries(root.resolve("do-archive.cbz"), "001.png");
        assertFalse(Files.exists(root.resolve("keep-folder.cbz")), "unselected folder not processed");
        assertFalse(Files.exists(root.resolve("keep-archive.cbz")), "unselected archive not processed");
        assertTrue(listener.log.stream().noneMatch(l -> l.contains("keep-")), "unselected inputs never touched");
        assertTrue(listener.log.stream().anyMatch(l -> l.contains("processing 2 of 4")), "selection is logged");
        assertNoLeftovers();
    }

    @Test
    void unselectedInputsSurviveDeleteOriginals() throws IOException {
        Path keepFolder = folderWithPages("keep-folder", 1);
        Path doFolder = folderWithPages("do-folder", 1);
        Path keepArchive = zipWithPages("keep-archive.zip", "001.png");
        Path doArchive = zipWithPages("do-archive.zip", "001.png");
        BatchOptions.Builder o = options();
        o.deleteOriginals(true);
        o.selectedInputs(List.of("do-folder", "do-archive.zip"));

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertFalse(Files.exists(doFolder), "selected folder deleted");
        assertFalse(Files.exists(doArchive), "selected archive deleted");
        assertTrue(Files.isRegularFile(keepFolder.resolve("001.png")), "unselected folder kept");
        assertTrue(Files.isRegularFile(keepArchive), "unselected archive kept");
        assertEquals(2, r.deletedInputs.size());
        assertNoLeftovers();
    }

    @Test
    void flattenModeHonoursTheSelectionOfTopLevelFolders() throws IOException {
        Files.createDirectories(root.resolve("seriesA/vol1"));
        writePng(root.resolve("seriesA/vol1/001.png"));
        Files.createDirectories(root.resolve("seriesB/vol1"));
        writePng(root.resolve("seriesB/vol1/001.png"));
        BatchOptions.Builder o = options();
        o.flattenDirectories(true);
        o.selectedInputs(List.of("seriesB"));

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertEquals(List.of(root.resolve("seriesB - vol1.cbz")), r.outputs);
        assertFalse(Files.exists(root.resolve("seriesA - vol1.cbz")));
    }

    @Test
    void emptySelectionProcessesNothing() throws IOException {
        Path book = folderWithPages("book", 1);
        BatchOptions.Builder o = options();
        o.deleteOriginals(true);
        o.selectedInputs(List.of());

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.outputs.isEmpty());
        assertTrue(Files.isRegularFile(book.resolve("001.png")));
        assertNoLeftovers();
    }

    @Test
    void selectedNameThatNoLongerExistsIsIgnored() throws IOException {
        folderWithPages("book", 1);
        BatchOptions.Builder o = options();
        o.selectedInputs(List.of("book", "gone"));

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertTrue(r.isCleanSuccess(), r.summary());
        assertEquals(1, r.outputs.size());
    }

    @Test
    void unselectedFolderAtDestinationIsSkippedWhenTheUserDeclines() throws IOException {
        Path book = folderWithPages("book", 1);
        Path other = Files.createDirectories(root.resolve("Other"));
        Files.write(other.resolve("keep.txt"), "x".getBytes(StandardCharsets.UTF_8));
        BatchOptions.Builder o = options();
        o.outputFormat(OutputFormat.FOLDER);
        o.deleteOriginals(true);
        o.useCustomTitle(true);
        o.customTitle("Other");
        o.selectedInputs(List.of("book"));
        FakeListener listener = new FakeListener();   // declines by default

        BatchResult r = BatchProcessor.run(o.build(), listener);

        assertEquals(List.of("Other"), listener.overwriteQuestions, "the user is asked once");
        assertTrue(r.outputs.isEmpty());
        assertEquals(1, r.skipped);
        assertTrue(Files.isRegularFile(other.resolve("keep.txt")), "unselected folder untouched");
        assertFalse(Files.exists(root.resolve("Other_original")), "unselected folder not moved aside");
        assertTrue(Files.isRegularFile(book.resolve("001.png")), "source kept because nothing was published");
        assertNoLeftovers();
    }

    @Test
    void unselectedFolderAtDestinationIsReplacedWhenTheUserAccepts() throws IOException {
        folderWithPages("book", 1);
        Path other = Files.createDirectories(root.resolve("Other"));
        Files.write(other.resolve("keep.txt"), "x".getBytes(StandardCharsets.UTF_8));
        BatchOptions.Builder o = options();
        o.outputFormat(OutputFormat.FOLDER);
        o.useCustomTitle(true);
        o.customTitle("Other");
        o.selectedInputs(List.of("book"));
        FakeListener listener = new FakeListener();
        listener.overwriteAnswer = true;

        BatchResult r = BatchProcessor.run(o.build(), listener);

        assertTrue(r.isCleanSuccess(), r.summary());
        assertEquals(List.of(other), r.outputs);
        assertTrue(Files.isRegularFile(other.resolve("001.png")), "output took the place of the folder");
        assertFalse(Files.exists(other.resolve("keep.txt")), "old content replaced");
        assertFalse(Files.exists(root.resolve("Other_original")), "no backup left behind");
        assertNoLeftovers();
    }

    @Test
    void unselectedArchiveAtDestinationIsSkippedWhenTheUserDeclines() throws IOException {
        Path book = folderWithPages("book", 1);
        Path archive = zipWithPages("book.cbz", "001.png", "002.png");
        byte[] before = Files.readAllBytes(archive);
        BatchOptions.Builder o = options();
        o.deleteOriginals(true);
        o.selectedInputs(List.of("book"));
        FakeListener listener = new FakeListener();

        BatchResult r = BatchProcessor.run(o.build(), listener);

        assertEquals(List.of("book.cbz"), listener.overwriteQuestions);
        assertTrue(r.outputs.isEmpty());
        assertEquals(1, r.skipped);
        assertArrayEquals(before, Files.readAllBytes(archive), "unselected archive untouched");
        assertFalse(Files.exists(root.resolve("book_original.cbz")), "unselected archive not moved aside");
        assertTrue(Files.isRegularFile(book.resolve("001.png")), "source kept because nothing was published");
        assertNoLeftovers();
    }

    @Test
    void unselectedArchiveAtDestinationIsReplacedWhenTheUserAccepts() throws IOException {
        Path book = folderWithPages("book", 1);
        Path archive = zipWithPages("book.cbz", "001.png", "002.png");
        BatchOptions.Builder o = options();
        o.deleteOriginals(true);
        o.selectedInputs(List.of("book"));
        FakeListener listener = new FakeListener();
        listener.overwriteAnswer = true;

        BatchResult r = BatchProcessor.run(o.build(), listener);

        assertTrue(r.isCleanSuccess(), r.summary());
        assertZipEntries(archive, "001.png");
        assertFalse(Files.exists(root.resolve("book_original.cbz")), "no backup left behind");
        assertFalse(Files.exists(book), "source deleted after publication");
        assertTrue(r.deletedInputs.contains(archive), "the replaced archive is reported as deleted");
        assertNoLeftovers();
    }

    @Test
    void acceptedOverwriteThatFailsToPublishRestoresTheUnselectedArchive() throws IOException {
        Path book = folderWithPages("book", 1);
        Path archive = zipWithPages("book.cbz", "001.png", "002.png");
        byte[] before = Files.readAllBytes(archive);
        BatchOptions.Builder o = options();
        o.deleteOriginals(true);
        o.selectedInputs(List.of("book"));
        FakeListener listener = new FakeListener();
        listener.overwriteAnswer = true;
        BatchProcessor.beforePublishHook = () -> { throw new IOException("disk full (injected)"); };
        try {
            BatchResult r = BatchProcessor.run(o.build(), listener);

            assertFalse(r.isCleanSuccess());
            assertTrue(r.outputs.isEmpty());
            assertArrayEquals(before, Files.readAllBytes(archive), "unselected archive restored in place");
            assertFalse(Files.exists(root.resolve("book_original.cbz")), "no stray backup left behind");
            assertTrue(Files.isRegularFile(book.resolve("001.png")), "source kept because the job failed");
            assertTrue(r.deletedInputs.isEmpty());
            assertNoLeftovers();
        } finally {
            BatchProcessor.beforePublishHook = null;
        }
    }

    @Test
    void declinedOverwriteIsReportedAsAWarning() throws IOException {
        folderWithPages("book", 1);
        zipWithPages("book.cbz", "001.png");
        BatchOptions.Builder o = options();
        o.selectedInputs(List.of("book"));

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertEquals(1, r.warnings.size(), "the skip shows up in the summary");
        assertTrue(r.warnings.get(0).contains("book.cbz"), r.warnings.get(0));
    }

    @Test
    void flattenModeKeepsTheTopLevelFolderWhenOneVolumeIsSkipped() throws IOException {
        Path series = Files.createDirectories(root.resolve("series"));
        Files.createDirectories(series.resolve("vol1"));
        writePng(series.resolve("vol1/001.png"));
        Files.createDirectories(series.resolve("vol2"));
        writePng(series.resolve("vol2/001.png"));
        Path existing = zipWithPages("series - vol1.cbz", "a.png", "b.png");
        byte[] before = Files.readAllBytes(existing);
        BatchOptions.Builder o = options();
        o.flattenDirectories(true);
        o.deleteOriginals(true);
        o.selectedInputs(List.of("series"));

        BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

        assertEquals(List.of(root.resolve("series - vol2.cbz")), r.outputs);
        assertEquals(1, r.skipped);
        assertArrayEquals(before, Files.readAllBytes(existing), "unselected archive untouched");
        assertTrue(Files.isRegularFile(series.resolve("vol1/001.png")), "folder kept: one volume was skipped");
        assertTrue(r.deletedInputs.isEmpty());
        assertNoLeftovers();
    }

    @Test
    void cancellingWhileAskedToOverwriteTouchesNothing() throws IOException {
        Path book = folderWithPages("book", 1);
        Path archive = zipWithPages("book.cbz", "001.png", "002.png");
        byte[] before = Files.readAllBytes(archive);
        BatchOptions.Builder o = options();
        o.deleteOriginals(true);
        o.selectedInputs(List.of("book"));
        FakeListener listener = new FakeListener();
        listener.cancelWhenAskedToOverwrite = true;

        BatchResult r = BatchProcessor.run(o.build(), listener);

        assertTrue(r.cancelled);
        assertTrue(r.outputs.isEmpty());
        assertTrue(r.warnings.isEmpty(), "a cancelled question is not a skip");
        assertArrayEquals(before, Files.readAllBytes(archive));
        assertTrue(Files.isRegularFile(book.resolve("001.png")));
        assertNoLeftovers();
    }

    @Test
    void acceptedOverwriteDoesNotDeleteADestinationThatChangedWhileAsked() throws IOException {
        assertStaleApprovalKeepsTheReplacement(null);
    }

    @Test
    void acceptedOverwriteDoesNotDeleteADestinationThatChangedDuringStaging() throws IOException {
        assertStaleApprovalKeepsTheReplacement("Creating CBZ archive");
    }

    /** Replaces the confirmed destination at the given moment; the replacement must survive as a backup. */
    private void assertStaleApprovalKeepsTheReplacement(String logTrigger) throws IOException {
        folderWithPages("book", 1);
        Path archive = zipWithPages("book.cbz", "001.png", "002.png");
        BatchOptions.Builder o = options();
        o.selectedInputs(List.of("book"));
        byte[] replacement = "a different file dropped here during the run".getBytes(StandardCharsets.UTF_8);
        Runnable replace = () -> {
            try {
                Files.write(archive, replacement);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        };
        FakeListener listener = new FakeListener();
        listener.overwriteAnswer = true;
        if (logTrigger == null) {
            listener.whenAskedToOverwrite = replace;
        } else {
            listener.runWhenLogContains(logTrigger, replace);
        }

        BatchResult r = BatchProcessor.run(o.build(), listener);

        assertZipEntries(archive, "001.png");
        assertArrayEquals(replacement, Files.readAllBytes(root.resolve("book_original.cbz")),
                "the replacement is kept, not deleted on a stale approval");
        assertTrue(r.deletedInputs.isEmpty());
        assertEquals(1, r.warnings.size(), r.warnings.toString());
        assertNoLeftovers();
    }

    @Test
    void unselectedLinkToASelectedFolderDoesNotMakeThatFolderLookUnselected() throws IOException {
        Path book = folderWithPages("book", 2);
        try {
            Files.createSymbolicLink(root.resolve("link"), book);
        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(false, "symbolic links not available here");
        }
        BatchOptions.Builder o = options();
        o.outputFormat(OutputFormat.FOLDER);       // output path == the selected source folder
        o.selectedInputs(List.of("book"));
        FakeListener listener = new FakeListener();
        listener.overwriteAnswer = true;

        BatchResult r = BatchProcessor.run(o.build(), listener);

        assertTrue(listener.overwriteQuestions.isEmpty(), "the folder is the job's own source, not an unselected item");
        assertTrue(r.isCleanSuccess(), r.summary());
        assertTrue(Files.isDirectory(root.resolve("book_original")), "own source kept as backup, as without the link");
    }

    @Test
    void itemAwaitingDeletionIsNotParkedUnderAPublicBackupName() throws IOException {
        folderWithPages("book", 1);
        Path archive = zipWithPages("book.cbz", "001.png", "002.png");
        Path publicBackup = root.resolve("book_original.cbz");
        byte[] foreign = "someone else's file".getBytes(StandardCharsets.UTF_8);
        BatchOptions.Builder o = options();
        o.selectedInputs(List.of("book"));
        FakeListener listener = new FakeListener();
        listener.overwriteAnswer = true;
        // Between moving the old archive aside and deleting it, a file takes the backup name.
        BatchProcessor.beforePublishHook = () -> Files.write(publicBackup, foreign);
        try {
            BatchResult r = BatchProcessor.run(o.build(), listener);

            assertTrue(r.isCleanSuccess(), r.summary());
            assertZipEntries(archive, "001.png");
            assertArrayEquals(foreign, Files.readAllBytes(publicBackup), "the foreign file is not deleted");
            assertNoLeftovers();
        } finally {
            BatchProcessor.beforePublishHook = null;
        }
    }

    @Test
    void changedDestinationSurvivesWhenNoBackupNameCanBeCreated() throws IOException {
        // A name long enough that "<name>.cbz.part" still fits but "<name>_original.cbz" does not.
        String stem = "b".repeat(244);
        boolean limited;
        try {
            Files.write(root.resolve(stem + ".cbz.part"), new byte[0]);
            Files.delete(root.resolve(stem + ".cbz.part"));
            try {
                Files.write(root.resolve(stem + "_original.cbz"), new byte[0]);
                Files.delete(root.resolve(stem + "_original.cbz"));
                limited = false;
            } catch (IOException e) {
                limited = true;
            }
        } catch (IOException | java.nio.file.InvalidPathException e) {
            limited = false;
        }
        assumeTrue(limited, "needs a file system with a 255-character name limit");
        try {
            folderWithPages(stem, 1);
        } catch (IOException e) {
            assumeTrue(false, "paths this long are not usable here");
        }
        Path archive = zipWithPages(stem + ".cbz", "001.png", "002.png");
        byte[] replacement = "a different file dropped here during the run".getBytes(StandardCharsets.UTF_8);
        BatchOptions.Builder o = options();
        o.selectedInputs(List.of(stem));
        FakeListener listener = new FakeListener();
        listener.overwriteAnswer = true;
        listener.runWhenLogContains("Creating CBZ archive", () -> {
            try {
                Files.write(archive, replacement);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });

        BatchResult r = BatchProcessor.run(o.build(), listener);

        assertFalse(r.isCleanSuccess(), "the output is given up");
        assertArrayEquals(replacement, Files.readAllBytes(archive), "the changed file is back in place after the run");
        assertNoLeftovers();
    }

    @Test
    void fileArrivingAtTheDestinationDuringPublicationIsNotReplaced() throws IOException {
        Path book = folderWithPages("book", 1);
        Path dest = root.resolve("book.cbz");
        byte[] arrived = "dropped here at the last moment".getBytes(StandardCharsets.UTF_8);
        BatchOptions.Builder o = options();
        o.deleteOriginals(true);
        BatchProcessor.beforePublishHook = () -> Files.write(dest, arrived);
        try {
            BatchResult r = BatchProcessor.run(o.build(), new FakeListener());

            assertFalse(r.isCleanSuccess());
            assertTrue(r.outputs.isEmpty());
            assertArrayEquals(arrived, Files.readAllBytes(dest), "the newcomer is untouched");
            assertTrue(Files.isRegularFile(book.resolve("001.png")), "source kept because the job failed");
            assertNoLeftovers();
        } finally {
            BatchProcessor.beforePublishHook = null;
        }
    }

    @Test
    void caseOnlyCollisionWithAnUnselectedArchiveIsAskedUnderItsListedName() throws IOException {
        Files.write(root.resolve("CaseProbe"), new byte[0]);
        boolean ignoresCase = Files.exists(root.resolve("caseprobe"));
        Files.delete(root.resolve("CaseProbe"));
        assumeTrue(ignoresCase, "needs a file system that ignores case");
        folderWithPages("book", 1);
        Path archive = zipWithPages("Book.cbz", "001.png", "002.png");
        byte[] before = Files.readAllBytes(archive);
        BatchOptions.Builder o = options();
        o.selectedInputs(List.of("book"));
        FakeListener listener = new FakeListener();

        BatchResult r = BatchProcessor.run(o.build(), listener);

        assertEquals(List.of("Book.cbz"), listener.overwriteQuestions, "asked under the listed spelling");
        assertTrue(r.outputs.isEmpty());
        assertArrayEquals(before, Files.readAllBytes(archive), "unselected archive untouched");
        assertNoLeftovers();
    }

    @Test
    void noQuestionIsAskedWhenNothingCollides() throws IOException {
        folderWithPages("book", 1);
        folderWithPages("other", 1);
        BatchOptions.Builder o = options();
        o.selectedInputs(List.of("book"));
        FakeListener listener = new FakeListener();

        BatchResult r = BatchProcessor.run(o.build(), listener);

        assertTrue(r.isCleanSuccess(), r.summary());
        assertTrue(listener.overwriteQuestions.isEmpty());
    }

    // ---- helpers --------------------------------------------------------------

    private static int colourOfEntry(Path zip, String entry) throws IOException {
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            BufferedImage img = ImageIO.read(zf.getInputStream(zf.getEntry(entry)));
            return img.getRGB(1, 1) & 0xffffff;
        }
    }


    private BatchOptions.Builder options() {
        BatchOptions.Builder o = BatchOptions.builder();
        o.rootFolder(root.toString());
        o.splitMode(SplitMode.NEVER);              // no split: keeps the tests about files, not pixels
        o.outputFormat(OutputFormat.CBZ);
        return o;
    }

    private Path folderWithPages(String name, int pages) throws IOException {
        Path dir = Files.createDirectories(root.resolve(name));
        for (int i = 1; i <= pages; i++) writePng(dir.resolve(String.format("%03d.png", i)));
        return dir;
    }

    private Path zipWithPages(String name, String... entryNames) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        for (String e : entryNames) entries.put(e, pngBytes());
        Path zip = root.resolve(name);
        writeZip(zip, entries);
        return zip;
    }

    private static void writeZip(Path zip, Map<String, byte[]> entries) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
    }

    private static void writePng(Path file) throws IOException {
        Files.write(file, pngBytes());
    }

    private static byte[] pngBytes() throws IOException {
        return pngBytes(0x000000);
    }

    private static byte[] pngBytes(int rgb) throws IOException {
        BufferedImage img = new BufferedImage(40, 60, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 60; y++) for (int x = 0; x < 40; x++) img.setRGB(x, y, rgb);
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        ImageIO.write(img, "png", bos);
        return bos.toByteArray();
    }

    private static void assertZipEntries(Path zip, String... expected) throws IOException {
        assertTrue(Files.isRegularFile(zip), "missing " + zip);
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            List<String> names = zf.stream().map(ZipEntry::getName).sorted().toList();
            assertEquals(Arrays.stream(expected).sorted().toList(), names);
        }
    }

    /** No workspace, staging or "_temp" artefacts may survive a run, whatever its outcome. */
    private void assertNoLeftovers() throws IOException {
        try (Stream<Path> s = Files.list(root)) {
            List<String> bad = s.map(p -> p.getFileName().toString())
                    .filter(n -> n.startsWith(".") || n.endsWith("_temp") || n.endsWith(".part"))
                    .toList();
            assertTrue(bad.isEmpty(), "leftovers in root: " + bad);
        }
    }

    /** Listener that can flip to cancelled when a given log line appears. */
    static final class FakeListener implements ProcessingListener {
        private volatile boolean cancelled;
        private String cancelTrigger;
        final List<String> log = new ArrayList<>();

        void cancelWhenLogContains(String fragment) { this.cancelTrigger = fragment; }

        private String actionTrigger;
        private Runnable action;

        void runWhenLogContains(String fragment, Runnable action) {
            this.actionTrigger = fragment;
            this.action = action;
        }

        @Override public boolean isCancelled() { return cancelled; }

        @Override public void log(String message) {
            log.add(message);
            if (cancelTrigger != null && message.contains(cancelTrigger)) cancelled = true;
            if (actionTrigger != null && message.contains(actionTrigger)) action.run();
        }

        @Override public void progress(String status, int percentage) {}

        boolean overwriteAnswer = false;
        boolean cancelWhenAskedToOverwrite = false;
        Runnable whenAskedToOverwrite;
        final List<String> overwriteQuestions = new ArrayList<>();

        @Override public boolean confirmOverwrite(String volume, Path existing) {
            overwriteQuestions.add(existing.getFileName().toString());
            if (cancelWhenAskedToOverwrite) cancelled = true;
            if (whenAskedToOverwrite != null) whenAskedToOverwrite.run();
            return overwriteAnswer;
        }
    }
}
