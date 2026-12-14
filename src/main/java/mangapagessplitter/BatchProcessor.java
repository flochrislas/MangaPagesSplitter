package mangapagessplitter;

import mangapagessplitter.archive.ExternalTools;
import mangapagessplitter.archive.RarArchive;
import mangapagessplitter.archive.ZipArchive;
import mangapagessplitter.image.AutoCrop;
import mangapagessplitter.image.AutoCropResult;
import mangapagessplitter.image.PageEncoder;
import mangapagessplitter.image.PageMetadata;
import mangapagessplitter.image.PageResize;
import mangapagessplitter.image.PageTransform;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import java.util.zip.ZipFile;

/**
 * Batch engine: discovers the volumes under a root folder, extracts archives into
 * an application-owned workspace, processes every image, publishes the outputs and
 * finally deletes the inputs the user asked to delete.
 *
 * <p>File-safety invariant: <b>an input is deleted only after every output derived
 * from it has been written, verified and moved into place, and never when the run
 * was cancelled.</b> Outputs are staged inside the workspace and moved into the
 * root in one step; an existing destination is renamed to a backup rather than
 * deleted, unless it is the job's own source and the user chose to delete originals,
 * or it is an unselected item the user explicitly agreed to overwrite
 * ({@link ProcessingListener#confirmOverwrite}).
 */
public class BatchProcessor {

    private static final List<String> IMAGE_EXTENSIONS = List.of(".jpg", ".jpeg", ".png", ".gif", ".bmp", ".webp");
    private static final List<String> ARCHIVE_EXTENSIONS = List.of(".rar", ".zip", ".cbr", ".cbz");

    /** Prefix of the per-run workspace directory created inside the root. */
    static final String WORKSPACE_PREFIX = ".mangapagessplitter-work-";

    private static ProcessingListener ui = null;

    /** An archive found in the root and where (if at all) it was extracted. */
    private static final class ExtractedArchive {
        final Path archive;
        final Path dir;
        boolean ok;

        ExtractedArchive(Path archive, Path dir) {
            this.archive = archive;
            this.dir = dir;
        }
    }

    /**
     * One folder of images to turn into one output.
     *
     * @param folder      where the images are
     * @param displayName name shown to the user and used for the output; "Parent - Leaf" in flatten mode
     * @param leafName    last path segment of the source, used for the custom-title number
     * @param archive     the original archive this folder was extracted from, or null for a user folder
     * @param topLevel    for user folders: the direct child of the root that contains this folder
     */
    private record InputJob(Path folder, String displayName, String leafName, Path archive, Path topLevel) {
    }

    /**
     * Runs the whole batch. Progress, log lines and cancellation go through
     * {@code listener}. Never throws for a single failed volume: those are reported
     * in the result and their inputs are left alone.
     */
    public static BatchResult run(BatchOptions o, ProcessingListener listener) throws IOException {
        ui = listener;
        BatchResult result = new BatchResult();

        Path root = Paths.get(o.rootFolder()).toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            throw new IOException("Root folder does not exist: " + root);
        }

        // Everything the root offers, then the part of it the user kept selected.
        List<Path> allInputs = discoverInputs(root);
        List<Path> selected = allInputs.stream()
                .filter(p -> o.includesInput(p.getFileName().toString()))
                .toList();
        if (selected.size() < allInputs.size()) {
            logMessage("Selection: processing " + selected.size() + " of " + allInputs.size()
                    + " folders/archives; the others are left untouched.");
        }

        Path workspace = Files.createTempDirectory(root, WORKSPACE_PREFIX);
        try {
            logMessage("Starting extraction of archives...");
            List<ExtractedArchive> archives = extractAllArchives(
                    selected.stream().filter(p -> !Files.isDirectory(p)).toList(), workspace, result);
            if (isCancelled()) {
                result.cancelled = true;
                logMessage("Processing cancelled by user.");
                return result;
            }

            List<InputJob> jobs = discoverJobs(root, selected.stream().filter(Files::isDirectory).toList(),
                    archives, o.flattenDirectories());
            logMessage("Processing " + jobs.size() + " folder" + (jobs.size() == 1 ? "" : "s") + "...");

            Set<Path> inputPaths = inputPaths(jobs, allInputs);
            Set<Path> unselected = allInputs.stream()
                    .filter(p -> !o.includesInput(p.getFileName().toString()))
                    .map(Path::normalize)
                    .collect(Collectors.toSet());
            Set<String> reservedNames = new HashSet<>();
            Map<InputJob, Path> published = new LinkedHashMap<>();
            List<InputJob> failed = new ArrayList<>();
            int index = 0;
            for (InputJob job : jobs) {
                if (isCancelled()) {
                    result.cancelled = true;
                    break;
                }
                updateProgress("Processing folder " + (index + 1) + "/" + jobs.size(),
                               (int) ((index * 100L) / jobs.size()));
                index++;
                try {
                    String outputName = resolveOutputName(job, o, root, reservedNames);
                    logMessage("Processing folder: " + outputName);
                    Path out = processFolderAndCreateOutput(job, root, workspace, outputName, o, inputPaths,
                            unselected, result);
                    if (out != null) {
                        // Record what really happened before looking at the cancel flag: the
                        // output is in place (and its source may already be gone).
                        published.put(job, out);
                        result.outputs.add(out);
                        logMessage("Created: " + out.getFileName());
                    }
                    if (isCancelled()) {
                        result.cancelled = true;
                        break;
                    }
                    if (out == null) {
                        // Nothing produced: give the name back so a later job can use it.
                        reservedNames.remove(outputName.toLowerCase(Locale.ROOT));
                        result.skipped++;
                    }
                } catch (IOException e) {
                    if (isCancelled()) {
                        result.cancelled = true;
                        break;
                    }
                    failed.add(job);
                    String msg = "Error processing folder " + job.displayName() + ": " + e.getMessage();
                    logMessage(msg);
                    result.failures.add(msg);
                }
            }

            if (result.cancelled) {
                logMessage(result.summary());
                return result;
            }

            updateProgress("Cleaning up...", 90);
            if (o.deleteOriginals()) {
                logMessage("Cleaning up: deleting inputs whose outputs were published...");
            }
            cleanUp(o, root, archives, jobs, published, failed, result);
            if (result.cancelled) {
                logMessage("Processing cancelled during cleanup. " + result.deletedInputs.size()
                        + " input(s) had already been deleted; the rest were kept.");
                return result;
            }

            updateProgress("Complete", 100);
            logMessage("Created " + result.outputs.size() + " " + o.outputFormat().plural());
            return result;
        } finally {
            if (!result.stranded.isEmpty()) {
                // It holds the only copy of something the user owns: never delete it.
                warn(result, "the working folder " + workspace.getFileName()
                        + " was kept because it still holds files that could not be moved back.");
            } else {
                try {
                    deleteDirectory(workspace);
                } catch (IOException e) {
                    warn(result, "failed to remove workspace " + workspace + ": " + e.getMessage());
                }
            }
        }
    }

    // ------------------------------------------------------------------ discovery

    /**
     * The folders and archives directly under {@code root} that a run can process,
     * sorted by path: every directory (except the engine's own workspaces) and every
     * regular file with an archive extension. This is the list a UI offers for
     * selection; {@link BatchOptions#selectedInputs()} refers to these by file name.
     */
    public static List<Path> discoverInputs(Path root) throws IOException {
        try (Stream<Path> s = Files.list(root)) {
            return s.filter(p -> Files.isDirectory(p)
                            ? !isWorkspaceDir(p)
                            : Files.isRegularFile(p) && isArchiveFile(p.toString()))
                    .sorted()
                    .toList();
        }
    }

    private static List<ExtractedArchive> extractAllArchives(List<Path> archives, Path workspace,
                                                             BatchResult result) {
        List<ExtractedArchive> out = new ArrayList<>();
        if (!archives.isEmpty()) {
            logMessage("Found " + archives.size() + " archives to extract");
        }

        int done = 0;
        for (Path archivePath : archives) {
            if (isCancelled()) {
                break;
            }
            updateProgress("Extracting archive " + (done + 1) + "/" + archives.size(),
                           (int) ((done * 100L) / archives.size()));

            String fileName = archivePath.getFileName().toString();
            String baseName = fileName.substring(0, fileName.lastIndexOf('.'));
            Path extractDir = uniqueChild(workspace, sanitizeName(baseName));
            ExtractedArchive ea = new ExtractedArchive(archivePath, extractDir);
            out.add(ea);
            try {
                Files.createDirectories(extractDir);
                String lower = fileName.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".rar") || lower.endsWith(".cbr")) {
                    RarArchive.extract(archivePath, extractDir, BatchProcessor::logMessage, BatchProcessor::isCancelled);
                } else {
                    ZipArchive.extract(archivePath.toFile(), extractDir.toFile(), BatchProcessor::isCancelled);
                    logMessage("Extracted: " + fileName);
                }
                ea.ok = true;
            } catch (IOException e) {
                if (isCancelled()) {
                    break;
                }
                String msg = "Error extracting archive " + fileName + ": " + e.getMessage();
                logMessage(msg);
                result.failures.add(msg);
            }
            done++;
        }
        logMessage("Extracted " + out.stream().filter(a -> a.ok).count() + " archives.");
        return out;
    }

    /**
     * Builds the jobs from the selected user folders directly under the root
     * ({@code topLevel}) and from the archives that were extracted.
     */
    private static List<InputJob> discoverJobs(Path root, List<Path> topLevel, List<ExtractedArchive> archives,
                                               boolean flatten) throws IOException {
        List<InputJob> jobs = new ArrayList<>();

        for (Path dir : topLevel) {
            if (flatten) {
                for (Path leaf : imageFolders(dir)) {
                    jobs.add(new InputJob(leaf, joinedName(root.relativize(leaf)),
                            leaf.getFileName().toString(), null, dir));
                }
            } else {
                jobs.add(new InputJob(dir, dir.getFileName().toString(),
                        dir.getFileName().toString(), null, dir));
            }
        }

        // Folders extracted from archives. Named after the archive, not the workspace dir.
        for (ExtractedArchive ea : archives) {
            if (!ea.ok) continue;
            String archiveName = ea.archive.getFileName().toString();
            String baseName = archiveName.substring(0, archiveName.lastIndexOf('.'));
            if (flatten) {
                for (Path leaf : imageFolders(ea.dir)) {
                    Path rel = ea.dir.relativize(leaf);
                    String name = rel.getNameCount() == 0 || rel.toString().isEmpty()
                            ? baseName : baseName + " - " + joinedName(rel);
                    String leafName = leaf.equals(ea.dir) ? baseName : leaf.getFileName().toString();
                    jobs.add(new InputJob(leaf, name, leafName, ea.archive, null));
                }
            } else {
                jobs.add(new InputJob(ea.dir, baseName, baseName, ea.archive, null));
            }
        }

        jobs.sort((x, y) -> x.displayName().compareTo(y.displayName()));
        return jobs;
    }

    /** Every directory at or below {@code start} that directly contains at least one image. */
    private static List<Path> imageFolders(Path start) throws IOException {
        try (Stream<Path> walk = Files.walk(start)) {
            return walk.filter(Files::isDirectory)
                       .filter(BatchProcessor::hasDirectImages)
                       .sorted()
                       .toList();
        }
    }

    private static boolean hasDirectImages(Path dir) {
        try (Stream<Path> children = Files.list(dir)) {
            return children.anyMatch(p -> Files.isRegularFile(p) && isImageFile(p.toString()));
        } catch (IOException e) {
            return false;
        }
    }

    private static String joinedName(Path relative) {
        return StreamSupport.stream(relative.spliterator(), false)
                .map(Path::toString)
                .collect(Collectors.joining(" - "));
    }

    private static boolean isWorkspaceDir(Path p) {
        return p.getFileName() != null && p.getFileName().toString().startsWith(WORKSPACE_PREFIX);
    }

    // ------------------------------------------------------------------ naming

    /**
     * Decides the output name for a job: the display name, or the custom title plus
     * the last number of the source name. The result is sanitised, must resolve to a
     * direct child of the root, and is made unique within this run.
     */
    private static String resolveOutputName(InputJob job, BatchOptions o, Path root, Set<String> reserved)
            throws IOException {
        String name = job.displayName();
        if (o.useCustomTitle()) {
            String number = extractLastNumber(job.leafName());
            name = o.customTitle() + (number.isEmpty() ? "" : " " + number);
        }
        name = sanitizeName(name);
        if (name.isEmpty() || name.equals(".") || name.equals("..")) {
            throw new IOException("Invalid output name \"" + name + "\" for " + job.displayName());
        }
        Path dest = root.resolve(name).normalize();
        if (!root.equals(dest.getParent()) || isWorkspaceDir(dest)) {
            throw new IOException("Output name \"" + name + "\" does not resolve inside the root folder");
        }

        String base = name;
        int n = 2;
        while (!reserved.add(name.toLowerCase(Locale.ROOT))) {
            name = base + " (" + n++ + ")";
        }
        return name;
    }

    /** Strips path separators, characters Windows forbids, control characters and trailing dots/spaces. */
    static String sanitizeName(String input) {
        if (input == null) return "";
        String s = input.replaceAll("[\\\\/:*?\"<>|\\u0000-\\u001F]", "").trim();
        while (s.endsWith(".") || s.endsWith(" ")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static Path uniqueChild(Path parent, String name) {
        if (name.isEmpty()) name = "archive";
        Path p = parent.resolve(name);
        int n = 2;
        while (Files.exists(p)) {
            p = parent.resolve(name + "~" + n++);
        }
        return p;
    }

    private static Path uniqueBackupPath(Path target) {
        return uniqueBackupPath(target, Files.isDirectory(target));
    }

    /** As above for a target that has already been moved away; {@code directory} says what it was. */
    private static Path uniqueBackupPath(Path target, boolean directory) {
        String fileName = target.getFileName().toString();
        int dot = directory ? -1 : fileName.lastIndexOf('.');
        String stem = dot > 0 ? fileName.substring(0, dot) : fileName;
        String ext = dot > 0 ? fileName.substring(dot) : "";
        Path p = target.resolveSibling(stem + "_original" + ext);
        int n = 2;
        while (Files.exists(p, LinkOption.NOFOLLOW_LINKS)) {
            p = target.resolveSibling(stem + "_original" + n++ + ext);
        }
        return p;
    }

    // ------------------------------------------------------------------ processing

    /**
     * Transforms every image of the job into the workspace, then stages and publishes
     * the output. Returns the published path, or null when the folder holds no images,
     * the run was cancelled, or the user declined to overwrite an unselected item that
     * already has the output's name. Throws when the output could not be produced; in that
     * case nothing in the root has been modified for this job.
     */
    private static Path processFolderAndCreateOutput(InputJob job, Path rootFolder, Path workspace,
                                                     String outputName, BatchOptions o, Set<Path> inputPaths,
                                                     Set<Path> unselected, BatchResult result) throws IOException {
        Path folder = job.folder();
        SplitMode splitMode = o.splitMode();
        boolean isJapaneseManga = o.japaneseManga();
        int skipImagesFromStart = o.skipImagesFromStart();
        int skipImagesFromEnd = o.skipImagesFromEnd();
        boolean rotateWideImages = o.rotateWideImages();
        int cropLeft = o.cropLeft(), cropRight = o.cropRight(), cropTop = o.cropTop(), cropBottom = o.cropBottom();
        boolean smartAutoCrop = o.smartAutoCrop();
        int smartAutoCropSensitivity = o.smartAutoCropSensitivity();
        int resizeHeight = o.resizeHeight();
        int jpegQuality = o.jpegQuality();
        boolean convertPngToJpeg = o.convertPngToJpeg();
        int resizedPages = 0;
        int keptLargerPages = 0;

        List<Path> imagePaths;
        List<Path> processedFiles = new ArrayList<>();

        // Find the image files. In flatten mode every image-bearing directory is its own
        // volume, so only direct children count; otherwise the whole tree is one volume.
        // Natural order (2 before 10) decides reading order and which pages the
        // skip-from-start/end counters hit.
        try (Stream<Path> files = o.flattenDirectories() ? Files.list(folder) : Files.walk(folder)) {
            imagePaths = files
                    .filter(Files::isRegularFile)
                    .filter(path -> isImageFile(path.toString()))
                    .sorted(Comparator.comparing(
                            (Path path) -> folder.relativize(path).toString(), NaturalOrder.INSTANCE))
                    .toList();
        }

        if (imagePaths.isEmpty()) {
            logMessage("No images found in: " + job.displayName());
            return null;
        }

        int totalImages = imagePaths.size();
        logMessage("Found " + totalImages + " images in " + job.displayName());

        // An unselected folder or archive already has the output's name: the user decides
        // now, before any work is done, whether it is replaced or this volume is skipped.
        // The destination is fixed here, once: what is confirmed is what gets published.
        OutputFormat format = effectiveFormat(o.outputFormat());
        Path destination = rootFolder.resolve(format == OutputFormat.FOLDER
                ? outputName : outputName + "." + format.extension());
        boolean overwriteExisting = false;
        String confirmedStamp = null;
        // The existing item under the name it was listed with, which on a file system
        // that ignores case may be spelled differently from the output.
        Path existing = unselectedEntryAt(destination, unselected);
        if (existing != null) {
            // Taken before asking: the answer is only valid for the item as it was then.
            confirmedStamp = entryStamp(existing);
            if (confirmedStamp == null) {
                throw new IOException("cannot read existing " + existing.getFileName());
            }
            if (ui == null || !ui.confirmOverwrite(job.displayName(), existing)) {
                if (!isCancelled()) {
                    warn(result, "Skipped " + job.displayName() + ": " + existing.getFileName()
                            + " already exists and was not selected; it was left untouched.");
                }
                return null;
            }
            overwriteExisting = true;
            logMessage("Overwriting unselected " + existing.getFileName() + " as requested.");
        }

        // Output pages are renumbered in reading order: 001.jpg, 002.jpg, ... (a split
        // spread takes two consecutive numbers). This guarantees the reader's order and
        // rules out name collisions between sub-folders or with pre-existing "_1" names.
        int pageWidth = Math.max(3, String.valueOf(totalImages * 2L).length());
        int[] pageSeq = {0};

        // Calculate which images to actually process with exceptions
        int firstImageToProcess = Math.min(skipImagesFromStart, totalImages);
        int lastImageToProcess = Math.max(0, totalImages - skipImagesFromEnd);
        int latestSinglePageImageIndex = -99;

        // Transformed pages go into the workspace, never next to the originals.
        Path tempDir = Files.createTempDirectory(workspace, "pages-");
        try {

        // Process each image
        for (int i = 0; i < imagePaths.size(); i++) {
            // Check if processing was cancelled
            if (Thread.currentThread().isInterrupted() || (ui != null && ui.isCancelled())) {
                return null;
            }

            // Update progress (for image processing within the current folder)
            if (totalImages > 0) {
                updateProgress("Processing image " + (i + 1) + "/" + totalImages +
                               " in " + folder.getFileName(), (i * 100) / totalImages);
            }

            Path imagePath = imagePaths.get(i);
            boolean shouldSplit = false;
            boolean isWideImage = false;
            boolean modified = false;

            // Check if this image should be skipped based on position
            boolean isExceptionImage = (i < firstImageToProcess) || (i >= lastImageToProcess);

            // Read image once and process entirely in memory
            try {
                BufferedImage img = ImageIO.read(imagePath.toFile());
                int autoSplitX = -1;
                if (img != null) {
                    // Apply smart autocrop first (also detects the spine/gutter for landscape spreads)
                    if (smartAutoCrop) {
                        AutoCropResult autoResult = AutoCrop.apply(img, smartAutoCropSensitivity, true,
                                BatchProcessor::logMessage);
                        if (autoResult.applied()) {
                            img = autoResult.image();
                            modified = true;
                            if (i < 3) {
                                logMessage(String.format(
                                    "Smart autocrop: %s (L=%d R=%d T=%d B=%d)",
                                    imagePath.getFileName(),
                                    autoResult.leftCropped(), autoResult.rightCropped(),
                                    autoResult.topCropped(), autoResult.bottomCropped()));
                            } else if (i == 3) {
                                logMessage("Smart autocrop applied to remaining images...");
                            }
                        }
                        autoSplitX = autoResult.splitX();
                    }

                    // Apply cropping in memory
                    if (cropLeft > 0 || cropRight > 0 || cropTop > 0 || cropBottom > 0) {
                        BufferedImage cropped = PageTransform.crop(img, cropLeft, cropRight, cropTop, cropBottom,
                                BatchProcessor::logMessage);
                        // Margins larger than the page are skipped: the page is then untouched.
                        if (cropped != img) {
                            img = cropped;
                            modified = true;

                            // Manual crop shifts the detected gutter coordinate leftward
                            if (autoSplitX > 0) {
                                autoSplitX -= cropLeft;
                                if (autoSplitX <= 0 || autoSplitX >= img.getWidth()) {
                                    autoSplitX = -1;
                                }
                            }

                            // Log only the first few cropped images to avoid flooding the log
                            if (i < 3) {
                                logMessage("Cropped image: " + imagePath.getFileName());
                            } else if (i == 3) {
                                logMessage("Cropping remaining images...");
                            }
                        }
                    }

                    int width = img.getWidth();
                    int height = img.getHeight();
                    isWideImage = width > height;

                    // Determine if this image should be split based on mode, dimensions, and exceptions
                    if (splitMode == SplitMode.ALL && !isExceptionImage) {
                        shouldSplit = true;
                    }
                    else if (splitMode == SplitMode.WIDE_ONLY && !isExceptionImage) {
                        // Try to preserve special double-page spreads that can exist within otherwise single page images
                        // Here we consider such special spread to be a wide image that is within 3 pages of the latest single page image
                        boolean isSpecialSpread = (i - latestSinglePageImageIndex < 3);
                        shouldSplit = isWideImage && !isSpecialSpread;
                        // Set the latest page index for single page images
                        if (!isWideImage) {
                            latestSinglePageImageIndex = i;
                        }
                        if (shouldSplit) {
                            logMessage("Auto-detected double page for: " + imagePath.getFileName());
                        }
                    }

                    // Rotate in memory if requested and not splitting
                    if (rotateWideImages && isWideImage && !shouldSplit) {
                        img = PageTransform.rotate(img);
                        modified = true;
                        logMessage("Rotated wide image: " + imagePath.getFileName());
                    }

                    if (isExceptionImage && splitMode.splits()) {
                        logMessage("Skipping split for exception image: " + imagePath.getFileName());
                    }

                    String sourceExt = extensionOf(imagePath);
                    boolean pageResized = false;
                    // True when shrinking is the only thing done to the page: then the
                    // original is still a valid output, and is kept if it is the smaller file.
                    boolean onlyResized = false;
                    if (!shouldSplit) {
                        // Resizing comes last, after crop and rotation. A page that is
                        // already small enough is returned as is and stays unmodified.
                        boolean resizable = true;
                        // A PNG page that changes format must be re-encoded even if untouched.
                        boolean converted = !PageEncoder.outputExtension(sourceExt, convertPngToJpeg)
                                .equalsIgnoreCase(sourceExt);
                        if (resizeHeight > 0 && !modified && !converted) {
                            // The page would be rewritten for its size alone: what a rewrite
                            // loses (animation frames, EXIF orientation) has to be handled.
                            if (img.getHeight() > resizeHeight && PageMetadata.isAnimated(imagePath)) {
                                warn(result, "Animated page not resized, to keep its frames: "
                                        + imagePath.getFileName());
                                resizable = false;
                            } else if (PageEncoder.isJpeg(sourceExt)) {
                                BufferedImage upright = PageTransform.orient(img,
                                        PageMetadata.exifOrientation(imagePath));
                                if (upright != img) {
                                    // The target applies to the page as displayed; rewritten
                                    // upright, it no longer needs its orientation tag.
                                    resizable = upright.getHeight() > resizeHeight;
                                    if (resizable) {
                                        img = upright;
                                    }
                                }
                            }
                        }
                        BufferedImage resized = resizable ? PageResize.toHeight(img, resizeHeight) : img;
                        if (resized != img) {
                            img = resized;
                            pageResized = true;
                            onlyResized = !modified;
                            modified = true;
                        }
                        if (converted) {
                            modified = true;
                            onlyResized = false;
                        }
                    }

                    if (shouldSplit) {
                        BufferedImage[] halves = PageTransform.split(img, isJapaneseManga, autoSplitX);
                        String splitDesc = (autoSplitX > 0)
                                ? " at detected gutter x=" + autoSplitX
                                : "";
                        logMessage("Split image (" + (isJapaneseManga ? "right to left" : "left to right") + ")"
                                + splitDesc + ": " + imagePath.getFileName());

                        // Second-pass autocrop on each half: cleans up any gutter whitespace
                        // that ended up on the inner side of a half after the split, plus any
                        // per-page watermark / page-number strip we didn't catch on the spread.
                        // Halves aren't spreads, so we ask smartAutoCropImage to skip gutter
                        // detection on them (avoids misleading log lines and spurious splits).
                        if (smartAutoCrop) {
                            for (int hi = 0; hi < halves.length; hi++) {
                                AutoCropResult postCrop = AutoCrop.apply(
                                        halves[hi], smartAutoCropSensitivity, false,
                                        BatchProcessor::logMessage);
                                if (postCrop.applied()) {
                                    halves[hi] = postCrop.image();
                                }
                            }
                        }
                        // Resizing comes last, so each half ends up at the target height.
                        int resizedHalves = 0;
                        for (int hi = 0; hi < halves.length; hi++) {
                            BufferedImage resized = PageResize.toHeight(halves[hi], resizeHeight);
                            if (resized != halves[hi]) {
                                halves[hi] = resized;
                                resizedHalves++;
                            }
                        }
                        String ext = PageEncoder.outputExtension(sourceExt, convertPngToJpeg);
                        Path firstPage = tempDir.resolve(pageName(++pageSeq[0], pageWidth, ext));
                        Path secondPage = tempDir.resolve(pageName(++pageSeq[0], pageWidth, ext));

                        PageEncoder.write(halves[0], ext, jpegQuality, firstPage);
                        PageEncoder.write(halves[1], ext, jpegQuality, secondPage);
                        resizedPages += resizedHalves;

                        processedFiles.add(firstPage);
                        processedFiles.add(secondPage);
                        logPageNames(i, imagePath, firstPage, secondPage);
                    } else if (modified) {
                        String ext = PageEncoder.outputExtension(sourceExt, convertPngToJpeg);
                        Path tempFile = tempDir.resolve(pageName(++pageSeq[0], pageWidth, ext));
                        PageEncoder.write(img, ext, jpegQuality, tempFile);
                        if (onlyResized && Files.size(tempFile) >= Files.size(imagePath)) {
                            // Fewer pixels but a bigger file (typically a page barely above
                            // the target, or a compact palette PNG): the original is better.
                            Files.copy(imagePath, tempFile, StandardCopyOption.REPLACE_EXISTING);
                            keptLargerPages++;
                        } else if (pageResized) {
                            resizedPages++;
                        }
                        processedFiles.add(tempFile);
                        logPageNames(i, imagePath, tempFile);
                    } else {
                        Path copy = copyUnchanged(imagePath, tempDir, ++pageSeq[0], pageWidth);
                        processedFiles.add(copy);
                        logPageNames(i, imagePath, copy);
                    }
                } else {
                    warn(result, "Unsupported image format, page copied unchanged: " + imagePath.getFileName());
                    processedFiles.add(copyUnchanged(imagePath, tempDir, ++pageSeq[0], pageWidth));
                }
            } catch (IOException e) {
                warn(result, "Page copied unchanged (" + e.getMessage() + "): " + imagePath.getFileName());
                processedFiles.add(copyUnchanged(imagePath, tempDir, ++pageSeq[0], pageWidth));
            }
        }
        if (isCancelled() || processedFiles.isEmpty()) {
            return null;
        }
        if (resizeHeight > 0 || convertPngToJpeg) {
            logMessage(sizeReport(resizeHeight, resizedPages, keptLargerPages, processedFiles.size(),
                    totalSize(imagePaths), totalSize(processedFiles)));
        }

        Path finalPath = destination;
        if (format == OutputFormat.FOLDER) {
            Path staged = Files.createTempDirectory(workspace, "out-");
            for (Path file : processedFiles) {
                Files.copy(file, staged.resolve(file.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
            publishDirectory(staged, finalPath, job, o.deleteOriginals(), inputPaths, overwriteExisting,
                    confirmedStamp, result);
            logMessage("Created output folder: " + finalPath.getFileName());
            return finalPath;
        }

        if (format != o.outputFormat()) {
            warn(result, "No WinRAR / rar installed: writing " + format
                    + " instead of " + o.outputFormat() + " for " + outputName);
        }
        String extension = "." + format.extension();
        Path staged = workspace.resolve(outputName + extension + ".part");
        logMessage("Creating " + format + " archive: " + finalPath.getFileName());
        switch (format) {
            case CBZ, ZIP -> {
                ZipArchive.create(processedFiles, staged.toFile(), BatchProcessor::isCancelled);
                verifyZip(staged, processedFiles.size());
            }
            case CBR, RAR -> {
                RarArchive.create(processedFiles, staged.toFile(), BatchProcessor::logMessage, BatchProcessor::isCancelled);
                if (!Files.isRegularFile(staged) || Files.size(staged) == 0) {
                    throw new IOException("archive was not written");
                }
            }
            case FOLDER -> throw new IllegalStateException("folder output is handled above");
        }
        publishFile(staged, finalPath, job, o.deleteOriginals(), overwriteExisting, confirmedStamp, result);
        return finalPath;

        } finally {
            try {
                deleteDirectory(tempDir);
            } catch (IOException e) {
                logMessage("Warning: failed to clean up temp directory: " + e.getMessage());
            }
        }
    }

    /** The format that will really be written: RAR/CBR degrade to ZIP/CBZ without a RAR tool. */
    private static OutputFormat effectiveFormat(OutputFormat format) {
        return format.needsRar() && ExternalTools.findRarCreator() == null ? format.fallbackWithoutRar() : format;
    }

    private static String extensionOf(Path image) {
        String name = image.getFileName().toString();
        return name.substring(name.lastIndexOf('.') + 1);
    }

    /** Zero-padded sequence name: {@code 007.jpg}. The extension is lower-cased for consistency. */
    private static String pageName(int seq, int width, String ext) {
        return String.format("%0" + width + "d.%s", seq, ext.toLowerCase(Locale.ROOT));
    }

    private static Path copyUnchanged(Path image, Path tempDir, int seq, int width) throws IOException {
        Path target = tempDir.resolve(pageName(seq, width, extensionOf(image)));
        Files.copy(image, target);
        return target;
    }

    /** Logs the original-to-output name mapping for the first few pages of a volume. */
    private static void logPageNames(int index, Path original, Path... outputs) {
        if (index < 3) {
            String names = Arrays.stream(outputs)
                    .map(p -> p.getFileName().toString())
                    .collect(Collectors.joining(", "));
            logMessage("Page " + original.getFileName() + " -> " + names);
        } else if (index == 3) {
            logMessage("Renumbering remaining pages...");
        }
    }

    private static long totalSize(List<Path> files) {
        long total = 0;
        for (Path file : files) {
            try {
                total += Files.size(file);
            } catch (IOException e) {
                // Only feeds the size report: a file that cannot be measured counts for nothing.
            }
        }
        return total;
    }

    /** One log line telling what resizing and re-encoding did to a volume's pages. */
    static String sizeReport(int resizeHeight, int resizedPages, int keptLargerPages, int totalPages,
                             long before, long after) {
        StringBuilder line = new StringBuilder();
        if (resizeHeight > 0) {
            line.append("Resized ").append(resizedPages).append(" of ").append(totalPages)
                .append(" pages to ").append(resizeHeight).append(" px high");
            if (keptLargerPages > 0) {
                line.append(" (").append(keptLargerPages)
                    .append(" left as they were: resizing would have made them larger)");
            }
            line.append("; ");
        }
        line.append("pages ").append(megabytes(before)).append(" -> ").append(megabytes(after));
        if (before > 0) {
            long percent = Math.round((after - before) * 100.0 / before);
            line.append(" (").append(percent > 0 ? "+" : "").append(percent).append("%)");
        }
        return line.toString();
    }

    private static String megabytes(long bytes) {
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private static void warn(BatchResult result, String message) {
        logMessage("Warning: " + message);
        result.warnings.add(message);
    }

    private static void verifyZip(Path zip, int expectedEntries) throws IOException {
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            if (zf.size() != expectedEntries) {
                throw new IOException("archive holds " + zf.size() + " entries, expected " + expectedEntries);
            }
        }
    }

    // ------------------------------------------------------------------ publication

    /**
     * Moves a fully written staged file to its destination. An existing file there is
     * moved aside first: to a unique "_original" backup that is kept, or, when it is this
     * job's own source archive and originals are to be deleted, to a temporary backup
     * that is removed only once the output is in place. If the final move fails the
     * original is put back, so no combination of outcomes leaves the user with nothing.
     * A directory in the way is never touched. With {@code overwriteExisting} (the user
     * agreed to replace an unselected input of that name) whatever is there is removed
     * once the output is in place.
     */
    private static void publishFile(Path staged, Path finalPath, InputJob job, boolean deleteOriginals,
                                    boolean overwriteExisting, String confirmedStamp,
                                    BatchResult result) throws IOException {
        if (!overwriteExisting && Files.exists(finalPath) && Files.isDirectory(finalPath)) {
            throw new IOException("destination " + finalPath.getFileName() + " is an existing folder");
        }
        boolean ownSource = Files.exists(finalPath) && job.archive() != null && Files.isSameFile(finalPath, job.archive());
        swapIntoPlace(staged, finalPath, overwriteExisting || (ownSource && deleteOriginals),
                overwriteExisting ? confirmedStamp : null, "archive", result);
    }

    /**
     * Moves a fully staged output directory to its destination with the same rules as
     * {@link #publishFile}: the existing directory is moved aside (kept as a backup, or
     * removed after success when it is the job's own source and originals are to be
     * deleted) and restored if the final move fails. A directory that is another input
     * folder of the root is refused, unless the user agreed to overwrite it
     * ({@code overwriteExisting}).
     */
    private static void publishDirectory(Path staged, Path finalPath, InputJob job, boolean deleteOriginals,
                                         Set<Path> inputPaths, boolean overwriteExisting, String confirmedStamp,
                                         BatchResult result) throws IOException {
        boolean ownSource = Files.exists(finalPath) && job.archive() == null && Files.isSameFile(finalPath, job.folder());
        if (Files.exists(finalPath) && !ownSource && !overwriteExisting && Files.isDirectory(finalPath)
                && inputPaths.contains(finalPath.normalize())) {
            throw new IOException("destination " + finalPath.getFileName() + " is another input folder");
        }
        swapIntoPlace(staged, finalPath, overwriteExisting || (ownSource && deleteOriginals),
                overwriteExisting ? confirmedStamp : null, "folder", result);
    }

    /**
     * The one place that touches a destination in the root. Order of operations:
     * existing destination -> backup, staged -> destination, then (only if asked and only
     * after success) backup -> deleted. Any failure of the second step restores the backup.
     *
     * <p>{@code confirmedStamp}, when not null, is the {@link #entryStamp} of the item the
     * user agreed to overwrite. It is compared with what was actually moved aside, so an
     * item that was replaced or modified since the question is kept as a backup instead
     * of being deleted on the strength of a stale answer.
     */
    private static void swapIntoPlace(Path staged, Path finalPath, boolean discardExisting, String confirmedStamp,
                                      String kind, BatchResult result) throws IOException {
        Path backup = null;
        boolean wasDirectory = false;
        if (Files.exists(finalPath)) {
            wasDirectory = Files.isDirectory(finalPath);
            // An item that is going to be deleted waits in the private workspace (where the
            // staged output is), not under a public name that something else could take over.
            backup = discardExisting
                    ? Files.createTempDirectory(staged.getParent(), "discard-").resolve(finalPath.getFileName())
                    : uniqueBackupPath(finalPath);
            Files.move(finalPath, backup);
            if (discardExisting && confirmedStamp != null && !confirmedStamp.equals(entryStamp(backup))) {
                discardExisting = false;
                warn(result, finalPath.getFileName() + " changed after you agreed to overwrite it;"
                        + " it was not deleted.");
                try {
                    backup = moveToPublicBackup(backup, finalPath, wasDirectory);
                } catch (IOException noBackupName) {
                    // No backup name available: put it back and give this output up.
                    try {
                        Files.move(backup, finalPath);
                    } catch (IOException stuck) {
                        strand(backup, result);
                        noBackupName.addSuppressed(stuck);
                    }
                    throw new IOException("could not preserve the changed " + finalPath.getFileName()
                            + " under a backup name: " + noBackupName.getMessage(), noBackupName);
                }
            }
            if (!discardExisting) {
                logMessage("Preserved existing " + finalPath.getFileName() + " as: " + backup.getFileName());
            }
        }
        try {
            moveIntoPlace(staged, finalPath);
        } catch (IOException e) {
            if (backup != null) {
                try {
                    Files.move(backup, finalPath);
                    logMessage("Publication failed; restored original " + kind + ": " + finalPath.getFileName());
                } catch (IOException restore) {
                    if (discardExisting) {
                        // It cannot go back and must not vanish with the workspace.
                        try {
                            backup = moveToPublicBackup(backup, finalPath, wasDirectory);
                        } catch (IOException stuck) {
                            strand(backup, result);
                            e.addSuppressed(stuck);
                        }
                    }
                    logMessage("Publication failed and the original could not be restored; it is kept as: "
                            + backup);
                }
            }
            throw e;
        }
        if (backup != null && discardExisting) {
            deleteDirectoryOrFile(backup);
            result.deletedInputs.add(finalPath);   // the original that lived at this path is gone
            logMessage("Replaced original " + kind + ": " + finalPath.getFileName());
        }
    }

    /**
     * Records that an item parked in the workspace could be moved neither back nor to a
     * backup name. The workspace is then kept at the end of the run, so the item survives.
     */
    private static void strand(Path parked, BatchResult result) {
        result.stranded.add(parked);
        warn(result, "could not move " + parked.getFileName() + " back into the folder; it is kept in: " + parked);
    }

    /** Moves an item parked in the workspace to a free "_original" name next to {@code finalPath}. */
    private static Path moveToPublicBackup(Path parked, Path finalPath, boolean directory) throws IOException {
        Path target = uniqueBackupPath(finalPath, directory);
        Files.move(parked, target);
        return target;
    }

    /** Test hook: when set, invoked right before the staged output is moved into the root. */
    static IOAction beforePublishHook = null;

    @FunctionalInterface
    interface IOAction {
        void run() throws IOException;
    }

    private static void moveIntoPlace(Path staged, Path finalPath) throws IOException {
        if (beforePublishHook != null) {
            beforePublishHook.run();
        }
        // The destination was just vacated. Should something land there in the meantime it
        // must not be replaced: a hard link is the one atomic operation that refuses an
        // occupied name. Folders, and files where links are unavailable, are moved instead.
        if (Files.isRegularFile(staged, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Files.createLink(finalPath, staged);
                try {
                    Files.delete(staged);
                } catch (IOException e) {
                    // the leftover link goes away with the workspace
                }
                return;
            } catch (FileAlreadyExistsException e) {
                throw occupied(finalPath);
            } catch (IOException | UnsupportedOperationException | SecurityException e) {
                // no hard links here: fall back to a move
            }
        }
        // A plain move within the root is a rename that refuses an occupied name: atomically
        // on Windows, by a check immediately before the rename elsewhere.
        try {
            Files.move(staged, finalPath);
        } catch (FileAlreadyExistsException e) {
            throw occupied(finalPath);
        }
    }

    private static IOException occupied(Path finalPath) {
        return new IOException("destination " + finalPath.getFileName()
                + " appeared during publication; nothing was overwritten");
    }

    private static void deleteDirectoryOrFile(Path p) throws IOException {
        if (Files.isDirectory(p)) {
            deleteDirectory(p);
        } else {
            Files.deleteIfExists(p);
        }
    }

    // ------------------------------------------------------------------ cleanup

    /**
     * Deletes the inputs that may be deleted: only sources of jobs that were published,
     * only when the user asked for it, and an archive only if every job derived from
     * it succeeded. Extracted folders live in the workspace and vanish with it.
     */
    private static void cleanUp(BatchOptions o, Path root, List<ExtractedArchive> archives, List<InputJob> jobs,
                                Map<InputJob, Path> published, List<InputJob> failed, BatchResult result) {
        if (!o.deleteOriginals()) {
            return;
        }

        // Original archives.
        for (ExtractedArchive ea : archives) {
            if (!ea.ok) continue;
            List<InputJob> derived = jobs.stream().filter(j -> ea.archive.equals(j.archive())).toList();
            boolean allPublished = !derived.isEmpty() && derived.stream().allMatch(published::containsKey);
            if (!allPublished) {
                logMessage("Keeping original archive (not fully processed): " + ea.archive.getFileName());
                continue;
            }
            if (!Files.exists(ea.archive) || result.outputs.stream().anyMatch(out -> samePath(out, ea.archive))) {
                continue; // already replaced by its own output, or moved aside as a backup
            }
            if (isCancelled()) {
                result.cancelled = true;
                return;
            }
            try {
                Files.delete(ea.archive);
                result.deletedInputs.add(ea.archive);
                logMessage("Deleted original archive: " + ea.archive.getFileName());
            } catch (IOException e) {
                logMessage("Error deleting archive: " + ea.archive + " - " + e.getMessage());
            }
        }

        // User folders. In flatten mode a top-level folder goes only when all of its volumes succeeded.
        Set<Path> topLevels = new HashSet<>();
        for (InputJob job : jobs) {
            if (job.archive() == null && job.topLevel() != null) topLevels.add(job.topLevel());
        }
        for (Path top : topLevels) {
            List<InputJob> under = jobs.stream().filter(j -> top.equals(j.topLevel())).toList();
            boolean allOk = under.stream().allMatch(published::containsKey);
            if (!allOk) {
                logMessage("Keeping original folder (not fully processed): " + top.getFileName());
                continue;
            }
            if (!Files.exists(top)) {
                continue; // already replaced by a same-name output
            }
            boolean holdsOutput = result.outputs.stream().anyMatch(out -> out.startsWith(top) || samePath(out, top));
            if (holdsOutput || !top.startsWith(root) || top.equals(root)) {
                continue;
            }
            if (isCancelled()) {
                result.cancelled = true;
                return;
            }
            try {
                deleteDirectory(top);
                result.deletedInputs.add(top);
                logMessage("Deleted original folder: " + top.getFileName());
            } catch (IOException e) {
                logMessage("Error deleting folder: " + top + " - " + e.getMessage());
            }
        }
    }

    /**
     * Every path an output must never be published over: the source folders of the jobs
     * and all folders and archives of the root, including those the user left unselected.
     */
    private static Set<Path> inputPaths(List<InputJob> jobs, List<Path> allInputs) {
        Set<Path> set = new HashSet<>();
        for (InputJob job : jobs) {
            if (job.archive() == null) {
                set.add(job.folder().normalize());
            }
        }
        for (Path input : allInputs) {
            set.add(input.normalize());
        }
        return set;
    }

    /**
     * The unselected direct child of the root that {@code destination} would land on, or
     * null. Entries are matched by name against the root's listing, never through a
     * link's target or a shared inode: an unselected link to a selected folder must not
     * make that folder look unselected. When the destination exists but no entry has
     * exactly its spelling, the file system ignores case and the spelling is ignored too.
     */
    private static Path unselectedEntryAt(Path destination, Set<Path> unselected) throws IOException {
        if (!Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        String name = destination.getFileName().toString();
        boolean exactEntryExists;
        try (Stream<Path> s = Files.list(destination.getParent())) {
            exactEntryExists = s.anyMatch(p -> p.getFileName().toString().equals(name));
        }
        for (Path p : unselected) {
            String other = p.getFileName().toString();
            if (exactEntryExists ? other.equals(name) : other.equalsIgnoreCase(name)) {
                return p;
            }
        }
        return null;
    }

    /**
     * Fingerprint of a directory entry (links not followed), or null when it cannot be
     * read. Two different stamps mean the entry was replaced or modified in between.
     */
    private static String entryStamp(Path p) {
        try {
            BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return a.fileKey() + "|" + a.isDirectory() + "|" + a.size() + "|"
                    + a.lastModifiedTime().toMillis() + "|" + a.creationTime().toMillis();
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean samePath(Path a, Path b) {
        try {
            return Files.exists(a) && Files.exists(b) && Files.isSameFile(a, b);
        } catch (IOException e) {
            return a.normalize().equals(b.normalize());
        }
    }

    // ------------------------------------------------------------------ helpers

    static boolean isCancelled() {
        return Thread.currentThread().isInterrupted() || (ui != null && ui.isCancelled());
    }

    private static void logMessage(String message) {
        System.out.println(message);
        if (ui != null) {
            ui.log(message);
        }
    }

    private static void updateProgress(String status, int percentage) {
        if (ui != null) {
            ui.progress(status, percentage);
        }
    }

    private static void deleteDirectory(Path directory) throws IOException {
        if (!Files.exists(directory)) return;
        try (Stream<Path> walk = Files.walk(directory)) {
            walk.sorted((a, b) -> b.compareTo(a)) // Reverse order to delete children first
                .forEach(path -> {
                    try {
                        Files.delete(path);
                    } catch (IOException e) {
                        System.err.println("Error deleting: " + path + " - " + e.getMessage());
                    }
                });
        }
    }

    private static boolean isImageFile(String filePath) {
        String lowerCase = filePath.toLowerCase(Locale.ROOT);
        return IMAGE_EXTENSIONS.stream().anyMatch(lowerCase::endsWith);
    }

    private static boolean isArchiveFile(String filePath) {
        String lowerCase = filePath.toLowerCase(Locale.ROOT);
        return ARCHIVE_EXTENSIONS.stream().anyMatch(lowerCase::endsWith);
    }

    private static String extractLastNumber(String name) {
        Matcher m = Pattern.compile("\\d+(?:-\\d+)?").matcher(name);
        String last = "";
        while (m.find()) last = m.group();
        return last;
    }
}
