package com.todayeat.upload;

import com.todayeat.common.ApiError;
import com.todayeat.common.BinaryValues;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.springframework.web.multipart.MultipartFile;

final class ImageValidation {
    private static final long MAX_BYTES = 8L * 1024 * 1024;
    private static final long MAX_PIXELS = 16_000_000;
    record ValidImage(String mime, byte[] hash, byte[] data) {}

    private ImageValidation() {}

    static ValidImage validate(MultipartFile part) {
        if (part.getSize() > MAX_BYTES) {
            throw ApiError.IMAGE_TOO_LARGE.exception();
        }
        String mime = part.getContentType();
        String name = part.getOriginalFilename();
        byte[] original;
        try {
            original = part.getBytes();
        } catch (IOException failure) {
            throw ApiError.UPLOAD_FAILED.exception();
        }
        return validateBytes(name, mime, original);
    }

    static ValidImage validateBytes(String name, String mime, byte[] original) {
        if (original.length > MAX_BYTES) {
            throw ApiError.IMAGE_TOO_LARGE.exception();
        }
        String format = format(name, mime);
        return new ValidImage(mime, BinaryValues.sha256(original), encode(decode(original, format), format));
    }

    private static String format(String filename, String mime) {
        String name = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        if ("image/png".equals(mime) && name.endsWith(".png")) {
            return "png";
        }
        if ("image/jpeg".equals(mime) && (name.endsWith(".jpg") || name.endsWith(".jpeg"))) {
            return "jpeg";
        }
        throw ApiError.IMAGE_UNSUPPORTED.exception();
    }

    private static BufferedImage decode(byte[] bytes, String format) {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw ApiError.IMAGE_UNSUPPORTED.exception();
            }
            var reader = readers.next();
            try {
                if (!format.equalsIgnoreCase(reader.getFormatName())) {
                    throw ApiError.IMAGE_UNSUPPORTED.exception();
                }
                var warned = new AtomicBoolean();
                reader.addIIOReadWarningListener((source, warning) -> warned.set(true));
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > MAX_PIXELS) {
                    throw ApiError.IMAGE_TOO_LARGE.exception();
                }
                BufferedImage image = reader.read(0);
                if (image == null || warned.get()) {
                    throw ApiError.IMAGE_UNSUPPORTED.exception();
                }
                return image;
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException failure) {
            throw ApiError.IMAGE_UNSUPPORTED.exception();
        }
    }

    private static byte[] encode(BufferedImage image, String format) {
        var bytes = new ByteArrayOutputStream();
        try (var output = new MemoryCacheImageOutputStream(bytes)) {
            if (!ImageIO.write(image, format, output)) {
                throw ApiError.IMAGE_UNSUPPORTED.exception();
            }
        } catch (IOException failure) {
            throw ApiError.IMAGE_UNSUPPORTED.exception();
        }
        return bytes.toByteArray();
    }
}
