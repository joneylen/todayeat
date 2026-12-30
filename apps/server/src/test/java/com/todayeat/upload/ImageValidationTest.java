package com.todayeat.upload;

import com.todayeat.common.ApiException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ImageValidationTest {
    @Test
    void stripsPngTextMetadataAndPreservesTransparency() throws Exception {
        byte[] png = image(2, 2, BufferedImage.TYPE_INT_ARGB, "png");
        byte[] text = "Description\0private fixture metadata".getBytes(StandardCharsets.US_ASCII);
        byte[] chunkType = "tEXt".getBytes(StandardCharsets.US_ASCII);
        var withMetadata = new ByteArrayOutputStream();
        withMetadata.write(png, 0, 33);
        try (var chunk = new DataOutputStream(withMetadata)) {
            chunk.writeInt(text.length);
            chunk.write(chunkType);
            chunk.write(text);
            var crc = new CRC32();
            crc.update(chunkType);
            crc.update(text);
            chunk.writeInt((int) crc.getValue());
            chunk.write(png, 33, png.length - 33);
        }
        var validated = ImageValidation.validate(new MockMultipartFile("file", "fixture.png", "image/png",
                withMetadata.toByteArray()));
        assertThat(new String(validated.data(), StandardCharsets.ISO_8859_1)).doesNotContain("private fixture metadata");
        assertThat(ImageIO.read(new java.io.ByteArrayInputStream(validated.data())).getColorModel().hasAlpha()).isTrue();
    }

    @Test
    void rejectsExcessiveDimensionsPriorToFullDecode() throws Exception {
        byte[] png = image(4001, 4000, BufferedImage.TYPE_BYTE_BINARY, "png");
        assertThatThrownBy(() -> ImageValidation.validate(new MockMultipartFile("file", "big.png", "image/png", png)))
                .isInstanceOf(ApiException.class).hasMessage("IMAGE_TOO_LARGE");
    }

    @Test
    void acceptsJpegAndRejectsInconsistentMediaType() throws Exception {
        byte[] jpeg = image(2, 2, BufferedImage.TYPE_INT_RGB, "jpeg");
        assertThat(ImageValidation.validate(new MockMultipartFile("file", "scene.JPG", "image/jpeg", jpeg)).mime())
                .isEqualTo("image/jpeg");
        assertThatThrownBy(() -> ImageValidation.validate(
                new MockMultipartFile("file", "scene.png", "image/png", jpeg)))
                .isInstanceOf(ApiException.class).hasMessage("IMAGE_UNSUPPORTED");
    }

    private byte[] image(int width, int height, int type, String format) throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, type), format, bytes);
        return bytes.toByteArray();
    }
}
