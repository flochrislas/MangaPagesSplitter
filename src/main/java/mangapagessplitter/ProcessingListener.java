package mangapagessplitter;

import java.nio.file.Path;

/**
 * What the engine needs from whoever drives it: a cancellation flag, a sink for
 * human-readable log lines, a progress indicator and the one decision only the
 * user can take ({@link #confirmOverwrite}). Implementations are called
 * from the processing thread and must hop to their own UI thread if needed.
 */
public interface ProcessingListener {

    boolean isCancelled();

    void log(String message);

    void progress(String status, int percentage);

    /**
     * Asked when the output of {@code volume} would take the place of {@code existing},
     * a folder or archive of the root that the user left unselected ({@code existing}
     * is that item as listed, which may differ in case from the output's name). Returning true
     * lets the engine replace it (the existing item is deleted once the output is in
     * place); returning false skips the volume and leaves both untouched. Blocks the
     * engine until answered. The default never overwrites.
     */
    default boolean confirmOverwrite(String volume, Path existing) {
        return false;
    }
}
