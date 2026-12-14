# Resize pages — design

Date: 2026-12-11

## Goal

Some volumes take too much disk space because their pages have a far higher
resolution than any reader needs. The app gets an optional step that shrinks
pages to a chosen height, keeping the aspect ratio, so those volumes can be
rewritten smaller. It is one more step of the existing batch: usable alone
(split mode "keep original") or together with cropping, splitting and rotation.

Out of scope: estimating the saving before the run (dropped during design),
writing WebP, enlarging pages.

## Behaviour

- **Target** is a page height in pixels. The width follows from the ratio:
  `round(width × target / height)`, at least 1.
- **Never enlarges.** A page whose height is at or below the target is not
  resized. If no other step touched it either, the original file is copied
  byte for byte, as today.
- **Never makes a page larger on disk.** When shrinking is the only thing done
  to a page and the result is not a smaller file than the original (a page
  barely above the target, a compact palette PNG), the original file is kept
  and the page is not counted as resized. Pages that are also cropped, split,
  rotated or converted are always rewritten.
- **Animated GIFs and rotated photos.** A page that would be rewritten for its
  size alone keeps what a rewrite would lose. A taller animated GIF or PNG is copied
  unchanged, with a warning. A JPEG with an EXIF orientation is measured and
  resized the way it is displayed, and written upright without the tag. (Pages
  that are also cropped, split or rotated are handled as before this feature:
  first frame only, stored orientation.)
- **Last step.** Resizing is applied to each output page after autocrop, manual
  crop, split, second-pass autocrop and rotation. The two halves of a split
  spread therefore each get the target height; a spread that is not split gets
  the same height and stays wider. Pages excluded from splitting by "skip
  splitting certain images" are still resized.
- **Scaling quality.** Large reductions are done by repeated halving followed by
  one bicubic step to the exact size, which avoids moiré on screentones.
  Grayscale pages stay grayscale, including opaque gray-only pages stored with a
  palette, in 1 bit or in 16 bits (they are scaled as 8-bit grayscale, since RGB
  would cancel the saving); pages with transparency keep it; all others are
  produced as RGB. Gray pages with transparency keep their exact shades (they
  are unpacked by hand, since drawing them would brighten them).
- **JPEG quality.** A setting from 50 to 100, default 85, used for every JPEG
  the app writes (resized or not). It replaces Java's implicit 75.
- **Convert PNG pages to JPEG** (optional, off by default). Every PNG page is
  written as `.jpg` at the JPEG quality, whether or not it was resized;
  transparency is flattened onto white, and gray-only pages become
  single-channel JPEGs. Independent of resizing.
- **Other formats.** GIF and BMP pages are resized and written in their own
  format. Pages Java cannot decode or encode (WebP) are copied unchanged with
  the existing warning.
- **Report.** When resizing or PNG conversion is on, the log states for each
  volume how many pages were resized and the total page size before and after,
  for example `Resized 182 of 190 pages to 1680 px high; pages 412.3 MB -> 148.0 MB (-64%)`.
  Pages kept because resizing would have made them larger are mentioned in that line.

## User interface

A new section "Image Resizing" in the options column, after "Image Rotation":

- checkbox "Resize pages taller than" followed by an editable list of heights
  and "px";
- checkbox "Convert PNG pages to JPEG";
- "JPEG quality (all rewritten pages)" spinner (50–100, default 85) with "%".

Preset heights, shown with a hint:

| Height | Hint |
|---|---|
| 1200 | compact, phones |
| 1448 | 6" e-readers |
| 1680 | 7" e-readers |
| 1920 | 8" e-readers, tablets |
| 2400 | high quality, large tablets |

The list is editable: any whole number from 400 to 10000 can be typed. An
invalid entry is reverted to the last valid height. Default selection: 1920.
The list is enabled only while the checkbox is ticked. The Process preview
gains a line for resizing, one for PNG conversion, and one stating the JPEG
quality whenever a step that rewrites pages is active.

## Code

- `image.PageResize` — pure scaling: `toHeight(BufferedImage, int)` returns the
  same instance when nothing has to change.
- `image.GrayPages` — package-private: turns gray-only pages stored in another
  layout (palette, 1-bit, 16-bit, gray with alpha) into 8-bit grayscale by
  copying sample values, without colour conversion.
- `image.PageMetadata` — reads a JPEG's EXIF orientation and tells whether a
  GIF or PNG is animated; `PageTransform.orient` redraws a page upright.
- `image.PageEncoder` — `write(BufferedImage, String format, int jpegQuality, Path)`
  writes a page (JPEG through an `ImageWriter` with explicit quality, flattening
  transparency onto white; other formats through `ImageIO`), and
  `outputExtension(String, boolean)` gives the extension a page is written with.
  Replaces `BatchProcessor.writeImage`.
- `BatchOptions` — `resizeHeight` (0 = off, otherwise 400–10000), `jpegQuality`
  (50–100, default 85), `convertPngToJpeg`; validated in `build()`.
- `BatchProcessor` — applies the resize as the last step for each output page,
  treats a PNG page as modified when conversion is on, and logs the per-volume
  report.
- `ui.MangaPagesSplitterUI` — the new section, the options passed to the
  builder, the preview lines.

## Testing

- `PageResizeTest`: ratio preserved, exact target height, no enlargement (same
  instance), grayscale stays grayscale with mid-grey preserved, alpha kept,
  very large reduction, 1-pixel minimum width.
- `PageEncoderTest`: lower quality gives a smaller JPEG, transparency is
  flattened to white, unknown format fails, extension mapping.
- `BatchOptionsTest`: defaults and validation of the three settings.
- `BatchProcessorResizeTest`: pages taller than the target are resized and keep their
  ratio, smaller pages are copied byte for byte, split then resize gives two
  pages of the target height, PNG conversion renames pages to `.jpg`, resize off
  leaves everything as before.

Tests stay portable (no platform-specific paths or tools).
