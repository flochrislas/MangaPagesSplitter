package mangapagessplitter;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * What actually happened during a run. The UI uses it to tell a clean success
 * apart from a partial one or a cancellation; the engine uses the same facts to
 * decide which inputs may be deleted.
 */
public final class BatchResult {

    /** Outputs that were fully written, verified and moved into place. */
    public final List<Path> outputs = new ArrayList<>();

    /** One human-readable line per job or archive that failed. */
    public final List<String> failures = new ArrayList<>();

    /** Non-fatal problems: a page copied unchanged, a format substituted, a leftover not removed. */
    public final List<String> warnings = new ArrayList<>();

    /** Source folders and archives that were actually deleted (only ever after their output was published). */
    public final List<Path> deletedInputs = new ArrayList<>();

    /**
     * Existing items that were moved into the run's working folder and could be moved
     * neither back nor to a backup name. When not empty the working folder is kept, so
     * these paths stay valid after the run.
     */
    public final List<Path> stranded = new ArrayList<>();

    /**
     * Jobs that produced nothing: their folder held no images, or the user chose not
     * to overwrite an unselected item that already had the output's name.
     */
    public int skipped = 0;

    /**
     * True when the user cancelled before the run finished. No further inputs are deleted
     * once the flag is seen; {@link #deletedInputs} lists what had already been removed.
     */
    public boolean cancelled = false;

    public boolean isCleanSuccess() {
        return !cancelled && failures.isEmpty();
    }

    public String summary() {
        if (cancelled) {
            String deleted = deletedInputs.isEmpty()
                    ? "No input files were deleted."
                    : deletedInputs.size() + " input(s) were deleted before cancelling; the rest were kept.";
            return "Processing cancelled. " + outputs.size() + " output(s) created. " + deleted;
        }
        String warn = warnings.isEmpty() ? "" : " " + warnings.size() + " warning(s).";
        if (failures.isEmpty()) {
            return "Processing completed successfully: " + outputs.size() + " output(s) created." + warn;
        }
        return "Processing finished with " + failures.size() + " error(s): "
                + outputs.size() + " output(s) created. Inputs of failed items were kept." + warn;
    }
}
