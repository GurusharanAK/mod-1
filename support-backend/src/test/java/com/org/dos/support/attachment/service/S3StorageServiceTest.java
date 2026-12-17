package com.org.dos.support.attachment.service;

import com.org.dos.support.service.attachment.S3StorageService;
import com.org.dos.support.exception.BusinessException;
import com.org.dos.support.enums.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Unit tests for S3StorageService verifying MinIO/S3 upload, download, deletion,
 * error handling, and bucket initialization.
 * Traceability: FR-02, NFR-01, F-04
 */
@ExtendWith(MockitoExtension.class)
class S3StorageServiceTest {

    @Mock
    private S3Client s3Client;

    private S3StorageService storageService;

    private static final String BUCKET_NAME = "dos-attachments-test";
    private static final String ENDPOINT = "http://localhost:9000";

    @BeforeEach
    void setUp() {
        storageService = new S3StorageService(
                ENDPOINT,
                "us-east-1",
                "test-access-key",
                "test-secret-key",
                BUCKET_NAME,
                s3Client
        );
    }

    @Test
    @DisplayName("F-04: Successfully store file in S3 with metadata and path-style key")
    void shouldStoreFileSuccessfully() throws IOException {
        String key = "tickets/DOS-20261105-0001/screenshot.png";
        byte[] content = "image-binary-data".getBytes(StandardCharsets.UTF_8);
        ByteArrayInputStream inputStream = new ByteArrayInputStream(content);

        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().build());

        storageService.storeFile(key, inputStream, "image/png", content.length);

        ArgumentCaptor<PutObjectRequest> requestCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);
        ArgumentCaptor<RequestBody> bodyCaptor = ArgumentCaptor.forClass(RequestBody.class);
        verify(s3Client).putObject(requestCaptor.capture(), bodyCaptor.capture());

        PutObjectRequest capturedReq = requestCaptor.getValue();
        assertEquals(BUCKET_NAME, capturedReq.bucket());
        assertEquals(key, capturedReq.key());
        assertEquals("image/png", capturedReq.contentType());
        assertEquals((long) content.length, capturedReq.contentLength());
    }

    @Test
    @DisplayName("F-04: Successfully retrieve file stream from S3")
    void shouldRetrieveFileSuccessfully() throws IOException {
        String key = "tickets/DOS-20261105-0001/screenshot.png";
        byte[] expectedBytes = "file-contents-from-s3".getBytes(StandardCharsets.UTF_8);

        GetObjectResponse getResponse = GetObjectResponse.builder()
                .contentLength((long) expectedBytes.length)
                .contentType("image/png")
                .build();
        ResponseInputStream<GetObjectResponse> responseStream = new ResponseInputStream<>(
                getResponse,
                new ByteArrayInputStream(expectedBytes)
        );

        when(s3Client.getObject(any(GetObjectRequest.class))).thenReturn(responseStream);

        InputStream resultStream = storageService.getFile(key);
        assertNotNull(resultStream);
        byte[] readBytes = resultStream.readAllBytes();
        assertArrayEquals(expectedBytes, readBytes);

        ArgumentCaptor<GetObjectRequest> requestCaptor = ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(s3Client).getObject(requestCaptor.capture());
        assertEquals(BUCKET_NAME, requestCaptor.getValue().bucket());
        assertEquals(key, requestCaptor.getValue().key());
    }

    @Test
    @DisplayName("F-04: Missing S3 object throws ATTACHMENT_NOT_FOUND (404)")
    void shouldThrowAttachmentNotFoundWhenObjectMissing() {
        String key = "nonexistent/file.png";
        when(s3Client.getObject(any(GetObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("The specified key does not exist.").build());

        BusinessException ex = assertThrows(BusinessException.class, () -> storageService.getFile(key));
        assertEquals(ErrorCode.ATTACHMENT_NOT_FOUND, ex.getErrorCode());
    }

    @Test
    @DisplayName("F-04: S3 HTTP 404 response throws ATTACHMENT_NOT_FOUND")
    void shouldThrowAttachmentNotFoundOnS3Http404() {
        String key = "nonexistent/file.png";
        when(s3Client.getObject(any(GetObjectRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(404).message("Not Found").build());

        BusinessException ex = assertThrows(BusinessException.class, () -> storageService.getFile(key));
        assertEquals(ErrorCode.ATTACHMENT_NOT_FOUND, ex.getErrorCode());
    }

    @Test
    @DisplayName("F-04: S3 upload failure throws INTERNAL_SERVER_ERROR")
    void shouldThrowInternalServerErrorOnUploadFailure() {
        String key = "tickets/DOS-20261105-0001/screenshot.png";
        byte[] content = "test-bytes".getBytes(StandardCharsets.UTF_8);

        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenThrow(S3Exception.builder().statusCode(500).message("Internal S3 error").build());

        BusinessException ex = assertThrows(BusinessException.class, () ->
                storageService.storeFile(key, new ByteArrayInputStream(content), "image/png", content.length));
        assertEquals(ErrorCode.INTERNAL_SERVER_ERROR, ex.getErrorCode());
    }

    @Test
    @DisplayName("F-04: Successfully delete object from S3")
    void shouldDeleteFileSuccessfully() {
        String key = "tickets/DOS-20261105-0001/screenshot.png";
        when(s3Client.deleteObject(any(DeleteObjectRequest.class)))
                .thenReturn(DeleteObjectResponse.builder().build());

        storageService.deleteFile(key);

        ArgumentCaptor<DeleteObjectRequest> requestCaptor = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(s3Client).deleteObject(requestCaptor.capture());
        assertEquals(BUCKET_NAME, requestCaptor.getValue().bucket());
        assertEquals(key, requestCaptor.getValue().key());
    }

    @Test
    @DisplayName("F-04: Delete non-existent object handles NoSuchKeyException gracefully without error")
    void shouldHandleDeleteMissingObjectGracefully() {
        String key = "nonexistent/file.png";
        when(s3Client.deleteObject(any(DeleteObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("Key not found").build());

        assertDoesNotThrow(() -> storageService.deleteFile(key));
    }

    @Test
    @DisplayName("F-04: generateDownloadUrl returns consistent controller endpoint")
    void shouldGenerateDownloadUrl() {
        String url = storageService.generateDownloadUrl("tickets/123/file.png", "file.png");
        assertEquals("/api/v1/attachments/download?key=tickets/123/file.png", url);
    }

    @Test
    @DisplayName("F-04: ensureBucketExists creates bucket if NoSuchBucketException is thrown")
    void shouldCreateBucketWhenMissing() {
        when(s3Client.headBucket(any(HeadBucketRequest.class)))
                .thenThrow(NoSuchBucketException.builder().message("Bucket does not exist").build());
        when(s3Client.createBucket(any(CreateBucketRequest.class)))
                .thenReturn(CreateBucketResponse.builder().build());

        storageService.ensureBucketExists();

        verify(s3Client).headBucket(any(HeadBucketRequest.class));
        verify(s3Client).createBucket(any(CreateBucketRequest.class));
    }

    @Test
    @DisplayName("F-04: Validation rejects null storage key or stream")
    void shouldRejectNullInputs() {
        assertThrows(BusinessException.class, () -> storageService.storeFile(null, new ByteArrayInputStream(new byte[0]), "image/png", 0));
        assertThrows(BusinessException.class, () -> storageService.storeFile("key", null, "image/png", 0));
        assertThrows(BusinessException.class, () -> storageService.getFile(null));
    }
}

