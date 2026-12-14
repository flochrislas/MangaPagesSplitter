package mangapagessplitter.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class LocationTextTest {

    @TempDir
    Path dir;

    private static void assertSameFolder(Path expected, File actual) throws IOException {
        assertEquals(expected.toRealPath(), actual.toPath().toRealPath());
    }

    @Test
    void quotesAreRemovedOnlyAsAMatchingPair() {
        assertEquals("C:\\Manga", LocationText.unquote("\"C:\\Manga\""));
        assertEquals("/home/u/My Manga", LocationText.unquote("'/home/u/My Manga'"));
        assertEquals(" /a ", LocationText.unquote("\" /a \""));
        assertEquals("\"/a'", LocationText.unquote("\"/a'"));
        assertEquals("\"/a", LocationText.unquote("\"/a"));
        assertEquals("/a", LocationText.unquote("/a"));
        assertEquals("", LocationText.unquote("\"\""));
        assertEquals("\"", LocationText.unquote("\""));
        assertEquals("", LocationText.unquote(""));
    }

    @Test
    void plainPaddedAndQuotedPathsNameTheFolder() throws IOException {
        Path manga = Files.createDirectory(dir.resolve("My Manga"));
        String path = manga.toString();
        assertSameFolder(manga, LocationText.folder(path));
        assertSameFolder(manga, LocationText.folder("  " + path + " \n"));
        assertSameFolder(manga, LocationText.folder("\"" + path + "\""));
        assertSameFolder(manga, LocationText.folder(" '" + path + "' "));
        assertSameFolder(manga, LocationText.folder("\" " + path + " \""));
        assertSameFolder(manga, LocationText.folder(path + File.separator));
    }

    @Test
    void quotedPathKeepsASpaceThatBelongsToTheFolderName() throws IOException {
        Path plain = Files.createDirectory(dir.resolve("Manga"));
        Path spaced;
        try {
            spaced = Files.createDirectory(dir.resolve("Manga "));
        } catch (IOException | java.nio.file.InvalidPathException e) {
            org.junit.jupiter.api.Assumptions.abort("no trailing spaces in names here: " + e);
            return;
        }
        // Windows silently drops the trailing space: the two names are then one folder.
        org.junit.jupiter.api.Assumptions.assumeFalse(Files.isSameFile(plain, spaced));
        File found = LocationText.folder("\"" + spaced + "\"");
        assertEquals(spaced.getFileName().toString(), found.getName());
        assertEquals(plain.getFileName().toString(), LocationText.folder("\"" + plain + "\"").getName());
    }

    @Test
    void textThatNamesNoFolderGivesNull() throws IOException {
        Path file = Files.createFile(dir.resolve("page.png"));
        assertNull(LocationText.folder(""));
        assertNull(LocationText.folder("   "));
        assertNull(LocationText.folder("\"\""));
        assertNull(LocationText.folder(file.toString()));
        assertNull(LocationText.folder(dir.resolve("missing").toString()));
        assertNull(LocationText.folder("\"" + dir.resolve("missing") + "\""));
    }
}
