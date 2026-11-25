package com.org.dos.support.attachment.service;

import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

import java.io.InputStream;
import java.net.URI;
import java.time.Duration;

/**
 * Amazon S3 and MinIO-compatible object storage service implementation.
 * Enforces path-style addressing for MinIO compatibility, environment-driven configuration,
 * and safe error handling for missing objects, storage failures, and bucket creation.
 * Traceability: FR-02, NFR-01, F-04
 */
@Service
@ConditionalOnProperty(name = "dos.storage.type", havingValue = "s3", matchIfMissing = false)
public class S3StorageService implements StorageService, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(S3StorageService.class);

    private final String endpoint;
    private final String region;
    private final String bucket;
    private final S3Client s3Client;
    private final S3Presigner s3Presigner;
    private final long presignedUrlExpirationSeconds;
    private final boolean usePresignedDownloadUrl;

    public S3StorageService(
            String endpoint,
            String region,
            String accessKey,
            String secretKey,
            String bucket,
            S3Client s3Client) {
        this(endpoint, region, accessKey, secretKey, bucket, s3Client, null, 900L, false);
    }

    @Autowired
    public S3StorageService(
            @Value("${dos.storage.s3.endpoint:http://localhost:9000}") String endpoint,
            @Value("${dos.storage.s3.region:us-east-1}") String region,
            @Value("${dos.storage.s3.access-key:}") String accessKey,
            @Value("${dos.storage.s3.secret-key:}") String secretKey,
            @Value("${dos.storage.s3.bucket:dos-attachments}") String bucket,
            @Autowired(required = false) S3Client s3Client,
            @Autowired(required = false) S3Presigner s3Presigner,
            @Value("${dos.storage.s3.presigned-url-expiration-seconds:900}") long presignedUrlExpirationSeconds,
            @Value("${dos.storage.s3.use-presigned-download-url:false}") boolean usePresignedDownloadUrl) {
        this.endpoint = endpoint;
        this.region = (region != null && !region.isBlank()) ? region : "us-east-1";
        this.bucket = (bucket != null && !bucket.isBlank()) ? bucket : "dos-attachments";
        this.presignedUrlExpirationSeconds = Math.max(30L, presignedUrlExpirationSeconds);
        this.usePresignedDownloadUrl = usePresignedDownloadUrl;

        if (s3Client != null) {
            this.s3Client = s3Client;
        } else {
            this.s3Client = buildS3Client(this.endpoint, this.region, accessKey, secretKey);
        }
        if (s3Presigner != null) {
            this.s3Presigner = s3Presigner;
        } else if (s3Client == null) {
            this.s3Presigner = buildS3Presigner(this.endpoint, this.region, accessKey, secretKey);
        } else {
            this.s3Presigner = null;
        }
    }

    @PostConstruct
    public void init() {
        try {
            ensureBucketExists();
        } catch (Exception e) {
            log.warn("Could not verify or create S3 bucket [{}] on startup: {}", bucket, e.getMessage());
        }
    }

    @Override
    public void storeFile(String storageKey, InputStream inputStream, String contentType, long sizeBytes) {
        if (storageKey == null || storageKey.isBlank()) {
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "Storage key cannot be null or empty");
        }
        if (inputStream == null) {
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "Input stream cannot be null");
        }

        String effectiveKey = sanitizeKey(storageKey);
        String effectiveContentType = (contentType != null && !contentType.isBlank())
                ? contentType
                : "application/octet-stream";

        try {
            PutObjectRequest putRequest = PutObjectRequest.builder()
                    .bucket(bucket)
                    .key(effectiveKey)
                    .contentType(effectiveContentType)
                    .contentLength(sizeBytes)
                    .build();

            s3Client.putObject(putRequest, RequestBody.fromInputStream(inputStream, sizeBytes));
            log.debug("Stored S3 object [{}] in bucket [{}] ({} bytes, mime={})", effectiveKey, bucket, sizeBytes, effectiveContentType);
        } catch (S3Exception e) {
            log.error("S3 error storing attachment [{}] in bucket [{}]: status={}, message={}",
                    effectiveKey, bucket, e.statusCode(), e.awsErrorDetails() != null ? e.awsErrorDetails().errorMessage() : e.getMessage(), e);
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "Failed to store file on S3 storage backend");
        } catch (Exception e) {
            log.error("Unexpected error storing attachment [{}] in bucket [{}]: {}", effectiveKey, bucket, e.getMessage(), e);
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "Failed to store file on storage backend");
        }
    }

    @Override
    public InputStream getFile(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) {
            throw new BusinessException(ErrorCode.ATTACHMENT_NOT_FOUND, "Storage key cannot be null or empty");
        }

        String effectiveKey = sanitizeKey(storageKey);
        try {
            GetObjectRequest getRequest = GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(effectiveKey)
                    .build();

            ResponseInputStream<GetObjectResponse> responseStream = s3Client.getObject(getRequest);
            log.debug("Retrieved S3 object [{}] from bucket [{}]", effectiveKey, bucket);
            return responseStream;
        } catch (NoSuchKeyException e) {
            log.warn("S3 object not found for key [{}] in bucket [{}]", effectiveKey, bucket);
            throw new BusinessException(ErrorCode.ATTACHMENT_NOT_FOUND, "Attachment file not found on storage backend");
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                log.warn("S3 object not found (HTTP 404) for key [{}] in bucket [{}]", effectiveKey, bucket);
                throw new BusinessException(ErrorCode.ATTACHMENT_NOT_FOUND, "Attachment file not found on storage backend");
            }
            log.error("S3 error retrieving file for key [{}] in bucket [{}]: status={}, message={}",
                    effectiveKey, bucket, e.statusCode(), e.awsErrorDetails() != null ? e.awsErrorDetails().errorMessage() : e.getMessage(), e);
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "Failed to retrieve attachment file");
        } catch (Exception e) {
            log.error("Unexpected error retrieving file for key [{}] in bucket [{}]: {}", effectiveKey, bucket, e.getMessage(), e);
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "Failed to retrieve attachment file");
        }
    }

    @Override
    public String generateDownloadUrl(String storageKey, String originalFileName) {
        if (usePresignedDownloadUrl && s3Presigner != null) {
            return generatePresignedDownloadUrl(storageKey, originalFileName);
        }
        return "/api/v1/attachments/download?key=" + sanitizeKey(storageKey);
    }

    public String generatePresignedDownloadUrl(String storageKey, String originalFileName) {
        if (s3Presigner == null) {
            return "/api/v1/attachments/download?key=" + sanitizeKey(storageKey);
        }
        String effectiveKey = sanitizeKey(storageKey);
        String disposition = (originalFileName != null && !originalFileName.isBlank())
                ? "inline; filename=\"" + originalFileName.replace("\"", "_") + "\""
                : "inline";

        GetObjectRequest getObjectRequest = GetObjectRequest.builder()
                .bucket(bucket)
                .key(effectiveKey)
                .responseContentDisposition(disposition)
                .build();

        GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
                .signatureDuration(Duration.ofSeconds(presignedUrlExpirationSeconds))
                .getObjectRequest(getObjectRequest)
                .build();

        return s3Presigner.presignGetObject(presignRequest).url().toString();
    }

    public long getPresignedUrlExpirationSeconds() {
        return presignedUrlExpirationSeconds;
    }

    @Override
    public void deleteFile(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) {
            return;
        }

        String effectiveKey = sanitizeKey(storageKey);
        try {
            DeleteObjectRequest deleteRequest = DeleteObjectRequest.builder()
                    .bucket(bucket)
                    .key(effectiveKey)
                    .build();

            s3Client.deleteObject(deleteRequest);
            log.debug("Deleted S3 object [{}] from bucket [{}]", effectiveKey, bucket);
        } catch (NoSuchKeyException e) {
            log.debug("S3 object to delete [{}] was not found in bucket [{}]; ignoring", effectiveKey, bucket);
        } catch (Exception e) {
            log.warn("Failed to delete S3 object [{}] from bucket [{}]: {}", effectiveKey, bucket, e.getMessage());
        }
    }

    /**
     * Verifies if the configured S3 bucket exists, attempting to create it if absent.
     */
    public void ensureBucketExists() {
        try {
            s3Client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
            log.info("Verified S3 bucket [{}] is accessible", bucket);
        } catch (NoSuchBucketException e) {
            createBucketInternal();
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                createBucketInternal();
            } else {
                log.warn("HeadBucket check on [{}] returned status {}: {}", bucket, e.statusCode(), e.getMessage());
            }
        }
    }

    private void createBucketInternal() {
        log.info("Bucket [{}] does not exist on storage backend; creating now...", bucket);
        s3Client.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
        log.info("Successfully created S3 bucket [{}]", bucket);
    }

    private S3Client buildS3Client(String endpoint, String region, String accessKey, String secretKey) {
        try {
            S3ClientBuilder builder = S3Client.builder()
                    .region(Region.of(region))
                    .forcePathStyle(true); // Required for MinIO

            if (endpoint != null && !endpoint.isBlank()) {
                builder.endpointOverride(URI.create(endpoint));
            }

            if (accessKey != null && !accessKey.isBlank() && secretKey != null && !secretKey.isBlank()) {
                builder.credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(accessKey, secretKey)
                ));
            } else {
                builder.credentialsProvider(DefaultCredentialsProvider.create());
            }

            return builder.build();
        } catch (Exception e) {
            log.error("Failed to construct S3Client for endpoint [{}]: {}", endpoint, e.getMessage(), e);
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "Invalid S3 storage configuration: " + e.getMessage());
        }
    }

    private S3Presigner buildS3Presigner(String endpoint, String region, String accessKey, String secretKey) {
        try {
            S3Presigner.Builder builder = S3Presigner.builder()
                    .region(Region.of(region))
                    .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build());

            if (endpoint != null && !endpoint.isBlank()) {
                builder.endpointOverride(URI.create(endpoint));
            }
            if (accessKey != null && !accessKey.isBlank() && secretKey != null && !secretKey.isBlank()) {
                builder.credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(accessKey, secretKey)
                ));
            } else {
                builder.credentialsProvider(DefaultCredentialsProvider.create());
            }
            return builder.build();
        } catch (Exception e) {
            log.warn("Could not initialize S3Presigner for endpoint [{}]: {}", endpoint, e.getMessage());
            return null;
        }
    }

    private String sanitizeKey(String key) {
        if (key == null) return "";
        return key.replace("\\", "/").replaceAll("^/+", "");
    }

    public String getBucket() {
        return bucket;
    }

    public String getEndpoint() {
        return endpoint;
    }

    @Override
    @PreDestroy
    public void close() {
        if (s3Presigner != null) {
            try {
                s3Presigner.close();
            } catch (Exception e) {
                log.debug("Error while closing S3Presigner: {}", e.getMessage());
            }
        }
        if (s3Client != null) {
            try {
                s3Client.close();
            } catch (Exception e) {
                log.debug("Error while closing S3Client: {}", e.getMessage());
            }
        }
    }
}

