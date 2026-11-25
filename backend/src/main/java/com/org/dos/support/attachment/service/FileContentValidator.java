package com.org.dos.support.attachment.service;

import com.org.dos.support.admin.service.DynamicConfigService;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import org.apache.tika.Tika;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * File validation service performing pure magic-byte inspection via Apache Tika,
 * metadata/EXIF stripping (PNG, JPEG, and RIFF-safe WebP), max size/count enforcement,
 * and SHA-256 checksum computation.
 * Traceability: FR-02, FR-27, NFR-01, P2 §3.2
 */
@Component
public class FileContentValidator {

    private static final Logger log = LoggerFactory.getLogger(FileContentValidator.class);
    private static final Set<String> PNG_METADATA_CHUNKS = Set.of("eXIf", "tEXt", "zTXt", "iTXt");
    private final Tika tika = new Tika();

    private final int maxFiles;
    private final long maxSizeBytes;
    private final Set<String> allowedContentTypes;
    private final DynamicConfigService dynamicConfigService;

    public FileContentValidator(
            int maxFiles,
            long maxSizeBytes,
            List<String> allowedContentTypes) {
        this(maxFiles, maxSizeBytes, allowedContentTypes, null);
    }

    @Autowired
    public FileContentValidator(
            @Value("${dos.attachments.max-files:5}") int maxFiles,
            @Value("${dos.attachments.max-size-bytes:10485760}") long maxSizeBytes,
            @Value("${dos.attachments.allowed-content-types:image/png,image/jpeg,image/gif,image/webp}") List<String> allowedContentTypes,
            @Autowired(required = false) DynamicConfigService dynamicConfigService) {
        this.maxFiles = maxFiles;
        this.maxSizeBytes = maxSizeBytes;
        this.allowedContentTypes = Set.copyOf(allowedContentTypes);
        this.dynamicConfigService = dynamicConfigService;
    }

    public ValidationResult validateAndInspect(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Attachment file is empty");
        }

        // 1. File Size Verification
        long effectiveMaxSizeBytes = dynamicConfigService != null
                ? dynamicConfigService.getLong("attachments.max-size-bytes", maxSizeBytes)
                : maxSizeBytes;
        if (file.getSize() > effectiveMaxSizeBytes) {
            log.warn("Attachment size {} exceeds configured limit of {} bytes", file.getSize(), effectiveMaxSizeBytes);
            throw new BusinessException(
                    ErrorCode.ATTACHMENT_LIMIT_EXCEEDED,
                    String.format("File '%s' exceeds the maximum allowed size of %d MB",
                            file.getOriginalFilename(), Math.max(1L, effectiveMaxSizeBytes / (1024 * 1024)))
            );
        }

        // 2. Pure Magic-Byte Content Type Detection via Apache Tika (no filename hint - P2 §3.2)
        String detectedContentType;
        try (InputStream is = file.getInputStream()) {
            detectedContentType = tika.detect(is);
        } catch (IOException e) {
            log.error("Failed to inspect file stream for '{}'", file.getOriginalFilename(), e);
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Unable to inspect file contents");
        }

        String normalizedType = normalizeMimeType(detectedContentType);
        if (!isAllowedContentType(normalizedType)) {
            log.warn("File '{}' detected as '{}', which is not in the allowed list: {}",
                    file.getOriginalFilename(), detectedContentType, allowedContentTypes);
            throw new BusinessException(
                    ErrorCode.INVALID_FILE_TYPE,
                    String.format("File '%s' has unsupported format '%s'. Only PNG, JPG, GIF, and WEBP images are permitted",
                            file.getOriginalFilename(), detectedContentType)
            );
        }

        // 3. Compute SHA-256 Checksum
        try (InputStream is = file.getInputStream()) {
            String sha256Hex = computeSha256(is.readAllBytes());
            return new ValidationResult(normalizedType, file.getSize(), sha256Hex);
        } catch (IOException e) {
            log.error("Failed to read bytes for checksum computation on '{}'", file.getOriginalFilename(), e);
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "Failed to compute file checksum");
        }
    }

    /**
     * Strips EXIF, XMP, and text metadata from supported image formats cleanly:
     * PNG & JPEG via container chunk removal + ImageIO re-encode; WebP via RIFF EXIF/XMP chunk removal.
     */
    public byte[] sanitizeBytes(byte[] rawBytes, String contentType) {
        if (rawBytes == null || rawBytes.length == 0 || contentType == null) {
            return rawBytes;
        }
        String normalized = normalizeMimeType(contentType);
        return switch (normalized) {
            case "image/png" -> stripPngMetadata(rawBytes);
            case "image/jpeg" -> stripJpegMetadata(rawBytes);
            case "image/webp" -> stripWebpMetadata(rawBytes);
            default -> rawBytes; // image/gif frames preserved cleanly
        };
    }

    public String computeSha256(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "SHA-256 unavailable");
        }
    }

    public void validateAttachmentCount(int existingCount, int incomingCount) {
        int effectiveMaxFiles = dynamicConfigService != null
                ? dynamicConfigService.getInt("attachments.max-files", maxFiles)
                : maxFiles;
        if (existingCount + incomingCount > effectiveMaxFiles) {
            log.warn("Total attachments ({}) would exceed limit of {}", existingCount + incomingCount, effectiveMaxFiles);
            throw new BusinessException(
                    ErrorCode.ATTACHMENT_LIMIT_EXCEEDED,
                    String.format("Exceeded maximum of %d attachments per ticket (current: %d, adding: %d)",
                            effectiveMaxFiles, existingCount, incomingCount)
            );
        }
    }

    private byte[] stripPngMetadata(byte[] input) {
        if (input.length < 24) {
            return input;
        }
        // Strip PNG eXIf/tEXt/zTXt/iTXt chunks directly so partial/custom streams are also stripped cleanly
        byte[] stripped = stripPngChunks(input);
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(stripped));
            if (image != null) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                if (ImageIO.write(image, "png", out) && out.size() > 0) {
                    return out.toByteArray();
                }
            }
        } catch (Exception ignored) {
            // Fall back to chunk-stripped PNG bytes
        }
        return stripped;
    }

    private byte[] stripPngChunks(byte[] input) {
        byte[] sig = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        if (input.length < 8 || !Arrays.equals(input, 0, 8, sig, 0, 8)) {
            return input;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(input.length);
        out.write(input, 0, 8);
        int pos = 8;
        while (pos + 12 <= input.length) {
            int len = ByteBuffer.wrap(input, pos, 4).getInt();
            if (len < 0 || pos + 12L + len > input.length) {
                return input;
            }
            String chunkType = new String(input, pos + 4, 4, StandardCharsets.US_ASCII);
            if (!PNG_METADATA_CHUNKS.contains(chunkType)) {
                out.write(input, pos, 12 + len);
            }
            pos += 12 + len;
            if ("IEND".equals(chunkType)) {
                break;
            }
        }
        return out.toByteArray();
    }

    private byte[] stripJpegMetadata(byte[] input) {
        if (input.length < 4 || (input[0] & 0xFF) != 0xFF || (input[1] & 0xFF) != 0xD8) {
            return input;
        }
        byte[] segmentStripped = stripJpegAppSegments(input);
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(segmentStripped));
            if (image != null) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                if (ImageIO.write(image, "jpg", out) && out.size() > 0) {
                    return out.toByteArray();
                }
            }
        } catch (Exception ignored) {
            // Fall back to segment-stripped JPEG bytes
        }
        return segmentStripped;
    }

    private byte[] stripJpegAppSegments(byte[] input) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(input.length);
        out.write(0xFF);
        out.write(0xD8);
        int pos = 2;
        while (pos + 1 < input.length) {
            if ((input[pos] & 0xFF) != 0xFF) {
                out.write(input, pos, input.length - pos);
                break;
            }
            int marker = input[pos + 1] & 0xFF;
            if (marker == 0xD9) { // EOI
                out.write(input, pos, 2);
                break;
            }
            if (marker == 0xDA) { // SOS - copy rest of entropy-coded stream verbatim
                out.write(input, pos, input.length - pos);
                break;
            }
            if (marker == 0x00 || (marker >= 0xD0 && marker <= 0xD8)) {
                out.write(input, pos, 2);
                pos += 2;
                continue;
            }
            if (pos + 4 > input.length) {
                out.write(input, pos, input.length - pos);
                break;
            }
            int segLen = ((input[pos + 2] & 0xFF) << 8) | (input[pos + 3] & 0xFF);
            if (segLen < 2 || pos + 2 + segLen > input.length) {
                return input;
            }
            // Strip APP1 (EXIF/XMP), APP2 (ICC/FPXR), APP13 (IPTC), COM (0xFE)
            boolean strip = marker == 0xE1 || marker == 0xE2 || marker == 0xED || marker == 0xFE;
            if (!strip) {
                out.write(input, pos, 2 + segLen);
            }
            pos += 2 + segLen;
        }
        return out.toByteArray();
    }

    private byte[] stripWebpMetadata(byte[] input) {
        if (input.length < 12) {
            return input;
        }
        String riff = new String(input, 0, 4, StandardCharsets.US_ASCII);
        String webp = new String(input, 8, 4, StandardCharsets.US_ASCII);
        if (!"RIFF".equals(riff) || !"WEBP".equals(webp)) {
            return input;
        }

        ByteArrayOutputStream chunksOut = new ByteArrayOutputStream(input.length);
        int pos = 12;
        while (pos + 8 <= input.length) {
            String fourCc = new String(input, pos, 4, StandardCharsets.US_ASCII);
            int chunkSize = ByteBuffer.wrap(input, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
            if (chunkSize < 0) {
                return input;
            }
            int paddedSize = chunkSize + (chunkSize % 2);
            if (pos + 8L + paddedSize > input.length) {
                // Handle unpadded final chunk gracefully
                if (pos + 8L + chunkSize > input.length) {
                    return input;
                }
                paddedSize = chunkSize;
            }
            if (!"EXIF".equals(fourCc) && !"XMP ".equals(fourCc)) {
                byte[] chunkCopy = Arrays.copyOfRange(input, pos, pos + 8 + paddedSize);
                if ("VP8X".equals(fourCc) && chunkCopy.length >= 12) {
                    // Clear EXIF (bit 3 = 0x08) and XMP (bit 2 = 0x04) feature flags in VP8X header
                    chunkCopy[8] = (byte) (chunkCopy[8] & ~0x0C);
                }
                chunksOut.writeBytes(chunkCopy);
            }
            pos += 8 + paddedSize;
        }

        byte[] payload = chunksOut.toByteArray();
        ByteArrayOutputStream finalOut = new ByteArrayOutputStream(12 + payload.length);
        finalOut.writeBytes("RIFF".getBytes(StandardCharsets.US_ASCII));
        finalOut.writeBytes(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(4 + payload.length).array());
        finalOut.writeBytes("WEBP".getBytes(StandardCharsets.US_ASCII));
        finalOut.writeBytes(payload);
        return finalOut.toByteArray();
    }

    private String normalizeMimeType(String mimeType) {
        if (mimeType == null) return "";
        String normalized = mimeType.toLowerCase().trim();
        if ("image/x-png".equals(normalized)) return "image/png";
        if ("image/pjpeg".equals(normalized)) return "image/jpeg";
        return normalized;
    }

    private boolean isAllowedContentType(String mimeType) {
        return !mimeType.isEmpty() && allowedContentTypes.contains(mimeType);
    }

    public record ValidationResult(String detectedContentType, long fileSizeBytes, String sha256Checksum) {}
}
