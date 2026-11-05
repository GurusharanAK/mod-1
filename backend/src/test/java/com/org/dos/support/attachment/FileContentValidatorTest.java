package com.org.dos.support.attachment;

import com.org.dos.support.attachment.service.FileContentValidator;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for FileContentValidator: magic-byte inspection, size and count limits, and SHA-256 verification.
 * Traceability: FR-02, FR-27, NFR-01
 */
class FileContentValidatorTest {

    private FileContentValidator validator;

    // Real magic byte headers for valid image types
    private static final byte[] PNG_BYTES = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D};
    private static final byte[] JPEG_BYTES = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46};
    private static final byte[] GIF_BYTES = new byte[]{0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 0x01, 0x00, 0x01, 0x00};

    @BeforeEach
    void setUp() {
        validator = new FileContentValidator(
                5,
                10 * 1024 * 1024,
                List.of("image/png", "image/jpeg", "image/gif", "image/webp")
        );
    }

    @Test
    @DisplayName("FR-02: Valid PNG file with proper magic bytes passes validation and computes SHA-256")
    void shouldAcceptValidPngFile() {
        MockMultipartFile file = new MockMultipartFile("files", "screenshot.png", "image/png", PNG_BYTES);

        FileContentValidator.ValidationResult result = validator.validateAndInspect(file);

        assertNotNull(result);
        assertEquals("image/png", result.detectedContentType());
        assertEquals(PNG_BYTES.length, result.fileSizeBytes());
        assertNotNull(result.sha256Checksum());
        assertEquals(64, result.sha256Checksum().length());
    }

    @Test
    @DisplayName("FR-02: Valid JPEG file with proper magic bytes passes validation")
    void shouldAcceptValidJpegFile() {
        MockMultipartFile file = new MockMultipartFile("files", "photo.jpg", "image/jpeg", JPEG_BYTES);

        FileContentValidator.ValidationResult result = validator.validateAndInspect(file);

        assertNotNull(result);
        assertEquals("image/jpeg", result.detectedContentType());
    }

    @Test
    @DisplayName("FR-27: Disguised text file renamed as .png is rejected via magic byte inspection")
    void shouldRejectDisguisedFileViaMagicByteDetection() {
        byte[] textBytes = "This is a malicious text payload disguised as an image".getBytes();
        MockMultipartFile fakeFile = new MockMultipartFile("files", "malicious.png", "image/png", textBytes);

        BusinessException ex = assertThrows(BusinessException.class, () -> validator.validateAndInspect(fakeFile));
        assertEquals(ErrorCode.INVALID_FILE_TYPE, ex.getErrorCode());
        assertTrue(ex.getMessage().contains("text/plain") || ex.getMessage().contains("unsupported"));
    }

    @Test
    @DisplayName("FR-02: File exceeding 10MB limit throws ATTACHMENT_LIMIT_EXCEEDED")
    void shouldRejectFileExceedingMaxSize() {
        // Construct file larger than configured limit
        FileContentValidator smallLimitValidator = new FileContentValidator(
                5,
                100, // 100 bytes limit
                List.of("image/png")
        );

        byte[] largeBytes = new byte[200];
        System.arraycopy(PNG_BYTES, 0, largeBytes, 0, PNG_BYTES.length);
        MockMultipartFile file = new MockMultipartFile("files", "large.png", "image/png", largeBytes);

        BusinessException ex = assertThrows(BusinessException.class, () -> smallLimitValidator.validateAndInspect(file));
        assertEquals(ErrorCode.ATTACHMENT_LIMIT_EXCEEDED, ex.getErrorCode());
    }

    @Test
    @DisplayName("FR-02: Attaching more than 5 files throws ATTACHMENT_LIMIT_EXCEEDED")
    void shouldRejectAttachmentCountExceedingFive() {
        // Current 4, adding 2 -> 6 > 5
        BusinessException ex = assertThrows(BusinessException.class,
                () -> validator.validateAttachmentCount(4, 2));

        assertEquals(ErrorCode.ATTACHMENT_LIMIT_EXCEEDED, ex.getErrorCode());
        assertTrue(ex.getMessage().contains("Exceeded maximum of 5 attachments"));
    }

    @Test
    @DisplayName("FR-02: Attaching up to 5 files succeeds")
    void shouldAllowUpToFiveAttachments() {
        assertDoesNotThrow(() -> validator.validateAttachmentCount(3, 2));
    }
}
