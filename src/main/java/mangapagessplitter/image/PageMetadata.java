package mangapagessplitter.image;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Iterator;
import java.util.Locale;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

/**
 * What a page file says about itself beyond its first decoded frame: the EXIF
 * orientation of a JPEG and whether a GIF or PNG is animated. Rewriting a page loses
 * both, so the engine asks before it re-encodes a page it could have copied.
 */
public final class PageMetadata {

    /** EXIF orientation of a page stored the way it is displayed. */
    public static final int UPRIGHT = 1;

    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};

    private PageMetadata() {}

    /**
     * EXIF orientation of a JPEG file, 1 to 8. Returns {@link #UPRIGHT} when the
     * file has none, is not a JPEG, or cannot be parsed.
     */
    public static int exifOrientation(Path jpeg) {
        try (InputStream in = new BufferedInputStream(Files.newInputStream(jpeg))) {
            return exifOrientation(in);
        } catch (IOException e) {
            return UPRIGHT;
        }
    }

    /**
     * Walks the JPEG marker segments up to the start of the image data, wherever
     * the EXIF segment sits among them, skipping the payload of every other one.
     */
    static int exifOrientation(InputStream stream) throws IOException {
        DataInputStream in = new DataInputStream(stream);
        try {
            if (in.readUnsignedByte() != 0xFF || in.readUnsignedByte() != 0xD8) {
                return UPRIGHT;
            }
            while (true) {
                if (in.readUnsignedByte() != 0xFF) {
                    return UPRIGHT;
                }
                int marker = in.readUnsignedByte();
                while (marker == 0xFF) {
                    marker = in.readUnsignedByte();     // fill bytes are allowed before a marker
                }
                if (marker == 0xDA || marker == 0xD9) {
                    return UPRIGHT;                     // image data: no more headers
                }
                if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                    continue;                           // markers without a payload
                }
                int length = in.readUnsignedShort() - 2;
                if (length < 0) {
                    return UPRIGHT;
                }
                if (marker == 0xE1 && length >= 14) {
                    byte[] payload = new byte[length];
                    in.readFully(payload);
                    if (payload[0] == 'E' && payload[1] == 'x' && payload[2] == 'i' && payload[3] == 'f'
                            && payload[4] == 0 && payload[5] == 0) {
                        return orientationFromTiff(payload, 6, payload.length);
                    }
                } else if (in.skipBytes(length) != length) {
                    return UPRIGHT;
                }
            }
        } catch (EOFException e) {
            return UPRIGHT;
        }
    }

    private static int orientationFromTiff(byte[] b, int tiff, int end) {
        boolean bigEndian;
        if (b[tiff] == 'M' && b[tiff + 1] == 'M') {
            bigEndian = true;
        } else if (b[tiff] == 'I' && b[tiff + 1] == 'I') {
            bigEndian = false;
        } else {
            return UPRIGHT;
        }
        if (u16(b, tiff + 2, bigEndian) != 42) {
            return UPRIGHT;
        }
        long directory = tiff + u32(b, tiff + 4, bigEndian);
        if (directory + 2 > end) {
            return UPRIGHT;
        }
        int entries = u16(b, (int) directory, bigEndian);
        for (int i = 0; i < entries; i++) {
            long entry = directory + 2 + 12L * i;
            if (entry + 12 > end) {
                break;
            }
            if (u16(b, (int) entry, bigEndian) == 0x0112) {
                int value = u16(b, (int) entry + 8, bigEndian);
                return value >= 1 && value <= 8 ? value : UPRIGHT;
            }
        }
        return UPRIGHT;
    }

    /**
     * True when the page file holds an animation that decoding its first frame
     * would lose: a GIF with several frames or an animated PNG. False for any
     * other format and for files that cannot be read.
     */
    public static boolean isAnimated(Path page) {
        String name = page.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".gif")) {
            return isAnimatedGif(page);
        }
        return name.endsWith(".png") && isAnimatedPng(page);
    }

    /** True when {@code gif} holds more than one frame. False when it cannot be read. */
    static boolean isAnimatedGif(Path gif) {
        Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("gif");
        if (!readers.hasNext()) {
            return false;
        }
        ImageReader reader = readers.next();
        try (ImageInputStream in = ImageIO.createImageInputStream(gif.toFile())) {
            if (in == null) {
                return false;
            }
            reader.setInput(in, true, true);
            // Reading the second frame's header is enough; counting all frames scans the file.
            reader.getWidth(1);
            return true;
        } catch (IndexOutOfBoundsException | IOException e) {
            return false;
        } finally {
            reader.dispose();
        }
    }

    /** True when {@code png} declares an animation (an {@code acTL} chunk before its image data). */
    static boolean isAnimatedPng(Path png) {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(png)))) {
            byte[] signature = new byte[PNG_SIGNATURE.length];
            in.readFully(signature);
            if (!Arrays.equals(signature, PNG_SIGNATURE)) {
                return false;
            }
            byte[] type = new byte[4];
            while (true) {
                long length = in.readInt() & 0xFFFFFFFFL;
                in.readFully(type);
                String chunk = new String(type, StandardCharsets.ISO_8859_1);
                if (chunk.equals("acTL")) {
                    return true;
                }
                if (chunk.equals("IDAT") || chunk.equals("IEND")) {
                    return false;
                }
                long toSkip = length + 4;               // payload and checksum
                while (toSkip > 0) {
                    long skipped = in.skip(toSkip);
                    if (skipped <= 0) {
                        in.readByte();                  // throws at the end of the file
                        skipped = 1;
                    }
                    toSkip -= skipped;
                }
            }
        } catch (IOException e) {
            return false;
        }
    }

    private static int u8(byte[] b, int i) {
        return b[i] & 0xFF;
    }

    private static int u16(byte[] b, int i, boolean bigEndian) {
        return bigEndian ? (u8(b, i) << 8) | u8(b, i + 1) : (u8(b, i + 1) << 8) | u8(b, i);
    }

    private static long u32(byte[] b, int i, boolean bigEndian) {
        long hi = u16(b, bigEndian ? i : i + 2, bigEndian);
        long lo = u16(b, bigEndian ? i + 2 : i, bigEndian);
        return (hi << 16) | lo;
    }
}
