package mangapagessplitter.ui;

import java.io.File;

/**
 * Reads what was typed or pasted into the Location field: a folder path, possibly
 * with stray spaces around it or wrapped in the quotes that file managers and
 * shells add to a copied path.
 */
final class LocationText {

    private LocationText() {}

    /**
     * The existing folder {@code text} names, or {@code null} when it names none.
     * The text is tried as it is first, so a folder whose name really carries spaces
     * or quotes at its ends is still reachable; then trimmed; then without its quotes,
     * exactly as quoted and finally with the quoted text trimmed too.
     */
    static File folder(String text) {
        if (text.isBlank()) {
            return null;
        }
        String trimmed = text.trim();
        String unquoted = unquote(trimmed);
        for (String candidate : new String[] {text, trimmed, unquoted, unquoted.trim()}) {
            if (!candidate.isEmpty()) {
                File dir = new File(candidate);
                if (dir.isDirectory()) {
                    return dir;
                }
            }
        }
        return null;
    }

    /** Removes one pair of matching quotes around {@code path}; what is inside is kept as it is. */
    static String unquote(String path) {
        if (path.length() >= 2) {
            char first = path.charAt(0);
            if ((first == '"' || first == '\'') && path.charAt(path.length() - 1) == first) {
                return path.substring(1, path.length() - 1);
            }
        }
        return path;
    }
}
