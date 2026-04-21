package com.smartbooking.resources;

import java.util.Arrays;
import java.util.Optional;

/**
 * The raster formats accepted for resource photographs, recognised by their leading bytes rather
 * than by the client's {@code Content-Type} alone. SVG is deliberately absent: it can carry script,
 * and photos are served from the application's own origin.
 *
 * <p>The image is not decoded on the server: decoding untrusted input is where image-library
 * vulnerabilities and decompression bombs live, and the browser decodes it anyway. The size cap,
 * the signature check, a fixed {@code Content-Type} and {@code nosniff} are the controls.
 */
public enum PhotoFormat {
    JPEG("image/jpeg", "jpg"),
    PNG("image/png", "png"),
    WEBP("image/webp", "webp");

    private static final byte[] JPEG_SIGNATURE = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};

    private final String contentType;
    private final String extension;

    PhotoFormat(String contentType, String extension) {
        this.contentType = contentType;
        this.extension = extension;
    }

    public String contentType() {
        return contentType;
    }

    public String extension() {
        return extension;
    }

    public static Optional<PhotoFormat> detect(byte[] content) {
        if (startsWith(content, 0, JPEG_SIGNATURE)) {
            return Optional.of(JPEG);
        }
        if (startsWith(content, 0, PNG_SIGNATURE)) {
            return Optional.of(PNG);
        }
        // RIFF container: "RIFF", 4-byte length, "WEBP".
        if (startsWith(content, 0, new byte[] {'R', 'I', 'F', 'F'}) && startsWith(content, 8, new byte[] {'W', 'E', 'B', 'P'})) {
            return Optional.of(WEBP);
        }
        return Optional.empty();
    }

    private static boolean startsWith(byte[] content, int offset, byte[] prefix) {
        return content.length >= offset + prefix.length
                && Arrays.equals(content, offset, offset + prefix.length, prefix, 0, prefix.length);
    }
}
