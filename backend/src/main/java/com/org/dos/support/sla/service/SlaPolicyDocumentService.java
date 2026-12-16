package com.org.dos.support.sla.service;

import com.org.dos.support.admin.service.DynamicConfigService;
import com.org.dos.support.attachment.model.AttachmentScanStatus;
import com.org.dos.support.attachment.service.MalwareScanner;
import com.org.dos.support.attachment.service.StorageService;
import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.auth.security.UserPrincipal;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.sla.dto.SlaPolicyDocumentResponse;
import com.org.dos.support.sla.model.SlaPolicyDocument;
import com.org.dos.support.sla.repository.SlaPolicyDocumentRepository;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.tika.Tika;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Manages versioned SLA policy documents (.pdf, .docx, .txt, .md), extracting clean UTF-8 text
 * for AI triage priority derivation while persisting original binaries safely in StorageService.
 */
@Service
public class SlaPolicyDocumentService {

    private static final Logger log = LoggerFactory.getLogger(SlaPolicyDocumentService.class);
    private static final long MAX_POLICY_DOC_BYTES = 10L * 1024L * 1024L;
    private static final int DEFAULT_SLA_DOC_MAX_CHARS = 12000;
    private static final int PREVIEW_CHARS = 500;
    private static final String PDF_MIME = "application/pdf";
    private static final String DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    private final SlaPolicyDocumentRepository documentRepository;
    private final StorageService storageService;
    private final MalwareScanner malwareScanner;
    private final DynamicConfigService dynamicConfigService;
    private final AuditService auditService;
    private final Tika tika = new Tika();

    @Autowired
    public SlaPolicyDocumentService(
            SlaPolicyDocumentRepository documentRepository,
            StorageService storageService,
            MalwareScanner malwareScanner,
            @Autowired(required = false) DynamicConfigService dynamicConfigService,
            @Autowired(required = false) AuditService auditService) {
        this.documentRepository = documentRepository;
        this.storageService = storageService;
        this.malwareScanner = malwareScanner;
        this.dynamicConfigService = dynamicConfigService;
        this.auditService = auditService;
    }

    @Transactional
    public SlaPolicyDocumentResponse uploadDocument(MultipartFile file, UserPrincipal actor) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "SLA policy document file is required");
        }
        if (file.getSize() > MAX_POLICY_DOC_BYTES) {
            throw new BusinessException(ErrorCode.ATTACHMENT_LIMIT_EXCEEDED,
                    "SLA policy document exceeds maximum allowed size of 10 MB");
        }

        String sanitizedFileName = sanitizeFileName(file.getOriginalFilename());
        String extension = extractExtension(sanitizedFileName);

        byte[] rawBytes;
        try {
            rawBytes = file.getBytes();
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Failed to read uploaded SLA policy document");
        }

        if (rawBytes.length == 0) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Uploaded SLA policy document is empty");
        }

        String canonicalMime = detectAndValidateMimeType(rawBytes, extension);

        MalwareScanner.ScanResult scanResult = malwareScanner.scan(rawBytes, sanitizedFileName, canonicalMime);
        if (scanResult == null || scanResult.status() == null) {
            throw new BusinessException(ErrorCode.MALWARE_SCAN_FAILED,
                    "Malware scanner returned empty result; SLA policy document rejected");
        }
        if (scanResult.status() == AttachmentScanStatus.INFECTED) {
            throw new BusinessException(ErrorCode.MALWARE_DETECTED,
                    "Malware detected in uploaded SLA policy document: " + scanResult.detail());
        }
        if (scanResult.status() != AttachmentScanStatus.CLEAN) {
            throw new BusinessException(ErrorCode.MALWARE_SCAN_FAILED,
                    "Malware scan failed (" + scanResult.status() + ") for SLA policy document: " + scanResult.detail());
        }

        String extractedText = normalizeWhitespace(extractText(rawBytes, canonicalMime));
        if (extractedText.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "SLA policy document contains no readable UTF-8 text");
        }

        int nextVersion = documentRepository.findMaxVersionNumber() + 1;
        String checksum = computeSha256(rawBytes);
        String storageKey = String.format("sla-policies/v%d_%s_%s",
                nextVersion, UUID.randomUUID().toString().substring(0, 8), sanitizedFileName);

        storageService.storeFile(storageKey, new ByteArrayInputStream(rawBytes), canonicalMime, rawBytes.length);
        registerRollbackStorageCleanup(storageKey);

        deactivateCurrentlyActive();

        String actorUsername = actor != null ? actor.getUsername() : "SYSTEM";
        SlaPolicyDocument entity = new SlaPolicyDocument(
                nextVersion,
                sanitizedFileName,
                canonicalMime,
                rawBytes.length,
                checksum,
                storageKey,
                extractedText,
                true,
                actorUsername
        );
        SlaPolicyDocument saved = documentRepository.saveAndFlush(entity);

        if (auditService != null) {
            auditService.logEvent(
                    "SLA_POLICY_DOCUMENT",
                    String.valueOf(saved.getId()),
                    "SLA_POLICY_DOC_UPLOADED",
                    actorUsername,
                    "USER",
                    "ROLE_ADMINISTRATOR",
                    Map.of(
                            "versionNumber", saved.getVersionNumber(),
                            "fileName", saved.getFileName(),
                            "contentType", saved.getContentType(),
                            "extractedCharCount", saved.getExtractedText().length()
                    )
            );
        }

        log.info("Uploaded and activated SLA policy document v{} [file={}, chars={}] by [{}]",
                saved.getVersionNumber(), saved.getFileName(), saved.getExtractedText().length(), actorUsername);

        return toResponse(saved);
    }

    @Transactional(readOnly = true)
    public List<SlaPolicyDocumentResponse> listDocuments() {
        return documentRepository.findAllByOrderByVersionNumberDesc().stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public Optional<ActiveSlaDocumentContext> getActiveDocumentContext() {
        return documentRepository.findFirstByActiveTrueOrderByUploadedAtDesc()
                .map(doc -> {
                    int maxChars = dynamicConfigService != null
                            ? Math.max(500, dynamicConfigService.getInt("ai.triage.sla-doc-max-chars", DEFAULT_SLA_DOC_MAX_CHARS))
                            : DEFAULT_SLA_DOC_MAX_CHARS;
                    String text = doc.getExtractedText();
                    if (text != null && text.length() > maxChars) {
                        text = text.substring(0, maxChars) + "\n[truncated to configured policy limit]";
                    }
                    return new ActiveSlaDocumentContext(doc.getVersionNumber(), doc.getFileName(), text);
                });
    }

    @Transactional
    public SlaPolicyDocumentResponse activateDocument(Long id, UserPrincipal actor) {
        SlaPolicyDocument target = documentRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,
                        "SLA policy document not found: " + id));

        deactivateCurrentlyActive();
        target.setActive(true);
        SlaPolicyDocument saved = documentRepository.saveAndFlush(target);

        String actorUsername = actor != null ? actor.getUsername() : "SYSTEM";
        if (auditService != null) {
            auditService.logEvent(
                    "SLA_POLICY_DOCUMENT",
                    String.valueOf(saved.getId()),
                    "SLA_POLICY_DOC_ACTIVATED",
                    actorUsername,
                    "USER",
                    "ROLE_ADMINISTRATOR",
                    Map.of(
                            "versionNumber", saved.getVersionNumber(),
                            "fileName", saved.getFileName()
                    )
            );
        }

        log.info("Activated SLA policy document v{} [id={}] by [{}]",
                saved.getVersionNumber(), saved.getId(), actorUsername);

        return toResponse(saved);
    }

    @Transactional(readOnly = true)
    public DownloadedDocument downloadDocument(Long id) {
        SlaPolicyDocument doc = documentRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,
                        "SLA policy document not found: " + id));
        return new DownloadedDocument(doc, storageService.getFile(doc.getStorageKey()));
    }

    private void deactivateCurrentlyActive() {
        List<SlaPolicyDocument> allDocs = documentRepository.findAll();
        boolean changed = false;
        for (SlaPolicyDocument existing : allDocs) {
            if (existing.isActive()) {
                existing.setActive(false);
                changed = true;
            }
        }
        if (changed) {
            documentRepository.saveAllAndFlush(allDocs);
        }
    }

    private void registerRollbackStorageCleanup(String storageKey) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == TransactionSynchronization.STATUS_ROLLED_BACK) {
                        storageService.deleteFile(storageKey);
                    }
                }
            });
        }
    }

    private String detectAndValidateMimeType(byte[] rawBytes, String extension) {
        String detectedRaw;
        try {
            detectedRaw = tika.detect(rawBytes);
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Unable to inspect SLA policy document bytes");
        }
        String normalizedDetected = detectedRaw != null ? detectedRaw.trim().toLowerCase(Locale.ROOT) : "";

        return switch (extension) {
            case ".pdf" -> {
                if (!PDF_MIME.equals(normalizedDetected)) {
                    throw new BusinessException(ErrorCode.INVALID_FILE_TYPE,
                            "File content does not match PDF format (detected: " + normalizedDetected + ")");
                }
                yield PDF_MIME;
            }
            case ".docx" -> {
                if (!normalizedDetected.contains("zip")
                        && !normalizedDetected.contains("ooxml")
                        && !DOCX_MIME.equals(normalizedDetected)) {
                    throw new BusinessException(ErrorCode.INVALID_FILE_TYPE,
                            "File content does not match DOCX format (detected: " + normalizedDetected + ")");
                }
                yield DOCX_MIME;
            }
            case ".txt" -> {
                if (!normalizedDetected.startsWith("text/")) {
                    throw new BusinessException(ErrorCode.INVALID_FILE_TYPE,
                            "File content does not match plain text format (detected: " + normalizedDetected + ")");
                }
                yield "text/plain";
            }
            case ".md" -> {
                if (!normalizedDetected.startsWith("text/")) {
                    throw new BusinessException(ErrorCode.INVALID_FILE_TYPE,
                            "File content does not match Markdown text format (detected: " + normalizedDetected + ")");
                }
                yield "text/markdown";
            }
            default -> throw new BusinessException(ErrorCode.INVALID_FILE_TYPE,
                    "Unsupported SLA policy document format. Only .pdf, .docx, .txt, and .md files are allowed.");
        };
    }

    private String extractText(byte[] rawBytes, String canonicalMime) {
        try {
            if (PDF_MIME.equals(canonicalMime)) {
                try (PDDocument pdf = Loader.loadPDF(rawBytes)) {
                    PDFTextStripper stripper = new PDFTextStripper();
                    return stripper.getText(pdf);
                }
            }
            if (DOCX_MIME.equals(canonicalMime)) {
                try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(rawBytes));
                     XWPFWordExtractor extractor = new XWPFWordExtractor(doc)) {
                    return extractor.getText();
                }
            }
            String text = new String(rawBytes, StandardCharsets.UTF_8);
            return text.startsWith("\uFEFF") ? text.substring(1) : text;
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("Failed to extract text from SLA policy document ({}): {}", canonicalMime, ex.getMessage());
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "Unable to extract readable text from SLA policy document");
        }
    }

    private String normalizeWhitespace(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("\r\n", "\n")
                .replace('\r', '\n')
                .replaceAll("[ \\t]+", " ")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
    }

    private String sanitizeFileName(String originalFilename) {
        String base = (originalFilename == null || originalFilename.isBlank()) ? "sla-policy.txt" : originalFilename;
        int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        String clean = base.replaceAll("[^A-Za-z0-9._-]", "_");
        return clean.length() > 180 ? clean.substring(clean.length() - 180) : clean;
    }

    private String extractExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot).toLowerCase(Locale.ROOT);
    }

    private String computeSha256(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "SHA-256 unavailable");
        }
    }

    private SlaPolicyDocumentResponse toResponse(SlaPolicyDocument doc) {
        String text = doc.getExtractedText() != null ? doc.getExtractedText() : "";
        String preview = text.length() > PREVIEW_CHARS ? text.substring(0, PREVIEW_CHARS) + "..." : text;
        return new SlaPolicyDocumentResponse(
                doc.getId(),
                doc.getVersionNumber(),
                doc.getFileName(),
                doc.getContentType(),
                doc.getFileSizeBytes(),
                doc.isActive(),
                doc.getUploadedBy(),
                doc.getUploadedAt(),
                text.length(),
                preview
        );
    }

    public record ActiveSlaDocumentContext(int versionNumber, String fileName, String extractedText) {}

    public record DownloadedDocument(SlaPolicyDocument document, InputStream contentStream) {}
}
