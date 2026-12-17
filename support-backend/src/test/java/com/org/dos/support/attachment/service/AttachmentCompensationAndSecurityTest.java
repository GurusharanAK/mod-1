package com.org.dos.support.attachment.service;

import com.org.dos.support.service.attachment.AttachmentService;
import com.org.dos.support.service.attachment.FileContentValidator;
import com.org.dos.support.service.attachment.StorageService;
import com.org.dos.support.enums.AttachmentScanStatus;
import com.org.dos.support.entity.TicketAttachment;
import com.org.dos.support.repository.TicketAttachmentRepository;
import com.org.dos.support.enums.Role;
import com.org.dos.support.entity.User;
import com.org.dos.support.security.UserContext;
import com.org.dos.support.security.UserPrincipal;
import com.org.dos.support.exception.BusinessException;
import com.org.dos.support.enums.ErrorCode;
import com.org.dos.support.entity.Ticket;
import com.org.dos.support.enums.TicketType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Focused tests for MinIO orphan-object cleanup and attachment authorization (F-5A1-01, F-5A1-02).
 */
@ExtendWith(MockitoExtension.class)
class AttachmentCompensationAndSecurityTest {

    @Mock
    private TicketAttachmentRepository attachmentRepository;

    @Mock
    private FileContentValidator validator;

    @Mock
    private StorageService storageService;

    @Mock
    private UserContext userContext;

    private AttachmentService attachmentService;

    private User requesterAlice;
    private User requesterBob;
    private Ticket ticketAlice;

    @BeforeEach
    void setUp() {
        attachmentService = new AttachmentService(
                attachmentRepository,
                validator,
                storageService,
                userContext
        );

        requesterAlice = new User("alice", "hash", "EMP-001", "Alice Smith", "alice@example.com",
                "IT", "HQ", "Eng", "mgr", Set.of(Role.ROLE_REQUESTER));
        requesterAlice.setId(101L);

        requesterBob = new User("bob", "hash", "EMP-002", "Bob Jones", "bob@example.com",
                "HR", "HQ", "Recruiter", "mgr", Set.of(Role.ROLE_REQUESTER));
        requesterBob.setId(102L);

        ticketAlice = new Ticket(
                "DOS-20261105-0001",
                "Alice's Issue",
                "Description",
                TicketType.INCIDENT,
                requesterAlice,
                requesterAlice.getEmployeeId(),
                requesterAlice.getFullName(),
                requesterAlice.getEmail(),
                requesterAlice.getDepartment(),
                requesterAlice.getLocation(),
                requesterAlice.getManagerName()
        );
        ticketAlice.setId(1001L);
    }

    @Test
    @DisplayName("1. Database failure after successful MinIO upload triggers compensating cleanup (F-5A1-01)")
    void testDatabaseFailureAfterMinIoUploadTriggersCompensatingCleanup() {
        MockMultipartFile file = new MockMultipartFile(
                "files", "screenshot.png", "image/png", new byte[]{1, 2, 3, 4}
        );

        when(validator.validateAndInspect(any(MultipartFile.class)))
                .thenReturn(new FileContentValidator.ValidationResult("image/png", 4L, "sha256-hash"));

        // Simulate database persistence failure after S3 upload
        when(attachmentRepository.save(any(TicketAttachment.class)))
                .thenThrow(new DataIntegrityViolationException("Database constraint failure during attachment save"));

        List<String> outUploadedKeys = new ArrayList<>();
        assertThrows(DataIntegrityViolationException.class, () ->
                attachmentService.processAndStoreAttachments(ticketAlice, new MultipartFile[]{file}, requesterAlice, outUploadedKeys)
        );

        // Verify storageService.storeFile was called
        verify(storageService, times(1)).storeFile(anyString(), any(InputStream.class), eq("image/png"), eq(4L));

        // Verify compensating cleanup deleted the uploaded object
        ArgumentCaptor<String> deletedKeyCaptor = ArgumentCaptor.forClass(String.class);
        verify(storageService, times(1)).deleteFile(deletedKeyCaptor.capture());
        assertTrue(deletedKeyCaptor.getValue().startsWith("tickets/DOS-20261105-0001/"));
    }

    @Test
    @DisplayName("2. Multi-file upload failure cleans up only objects from the failed operation (F-5A1-01)")
    void testMultiFileUploadFailureCleansUpOnlyObjectsFromFailedOperation() {
        MockMultipartFile file1 = new MockMultipartFile("files", "screen1.png", "image/png", new byte[]{1, 2});
        MockMultipartFile file2 = new MockMultipartFile("files", "screen2.png", "image/png", new byte[]{3, 4});
        MockMultipartFile file3 = new MockMultipartFile("files", "bad.exe", "application/x-dosexec", new byte[]{5, 6});

        when(validator.validateAndInspect(file1))
                .thenReturn(new FileContentValidator.ValidationResult("image/png", 2L, "sha-1"));
        when(validator.validateAndInspect(file2))
                .thenReturn(new FileContentValidator.ValidationResult("image/png", 2L, "sha-2"));
        // File 3 fails validation
        when(validator.validateAndInspect(file3))
                .thenThrow(new BusinessException(ErrorCode.INVALID_FILE_TYPE, "Disguised executable rejected"));

        when(attachmentRepository.save(any(TicketAttachment.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        List<String> outUploadedKeys = new ArrayList<>();
        assertThrows(BusinessException.class, () ->
                attachmentService.processAndStoreAttachments(ticketAlice, new MultipartFile[]{file1, file2, file3}, requesterAlice, outUploadedKeys)
        );

        // Verify files 1 and 2 were stored before file 3 failed
        verify(storageService, times(2)).storeFile(anyString(), any(InputStream.class), eq("image/png"), eq(2L));

        // Verify compensating cleanup deleted exactly the 2 stored objects from this failed batch
        ArgumentCaptor<String> deletedKeyCaptor = ArgumentCaptor.forClass(String.class);
        verify(storageService, times(2)).deleteFile(deletedKeyCaptor.capture());
        List<String> deletedKeys = deletedKeyCaptor.getAllValues();
        assertEquals(2, deletedKeys.size());
        assertTrue(deletedKeys.get(0).startsWith("tickets/DOS-20261105-0001/"));
        assertTrue(deletedKeys.get(1).startsWith("tickets/DOS-20261105-0001/"));
    }

    @Test
    @DisplayName("3. Successfully persisted objects are never deleted by compensation (F-5A1-01)")
    void testSuccessfullyPersistedObjectsAreNeverDeletedByCompensation() {
        String persistedKeyTicket1 = "tickets/DOS-20261105-0001/uuid_persisted.png";
        TicketAttachment existingAttachment = new TicketAttachment(
                ticketAlice, "persisted.png", persistedKeyTicket1, "image/png", 100L, "hash",
                AttachmentScanStatus.CLEAN, requesterAlice
        );
        existingAttachment.setId(99L);

        // Attachment repository returns existing attachment for ticketAlice (ID 1001)
        when(attachmentRepository.findByStorageKey(persistedKeyTicket1)).thenReturn(Optional.of(existingAttachment));

        // When compensation runs for a DIFFERENT ticket (ID 2002), it should refuse to delete ticketAlice's object
        Long failedTicketId = 2002L;
        attachmentService.cleanupOrphanObjects(List.of(persistedKeyTicket1), failedTicketId);

        // deleteFile should NOT have been called for the persisted key
        verify(storageService, never()).deleteFile(persistedKeyTicket1);
    }

    @Test
    @DisplayName("4. Cleanup failure does not hide the original exception (F-5A1-01)")
    void testCleanupFailureDoesNotHideOriginalException() {
        MockMultipartFile file = new MockMultipartFile("files", "screen.png", "image/png", new byte[]{1, 2});

        when(validator.validateAndInspect(any(MultipartFile.class)))
                .thenReturn(new FileContentValidator.ValidationResult("image/png", 2L, "sha-1"));

        // Storage store succeeds, but DB save fails with a specific exception
        DataIntegrityViolationException dbException = new DataIntegrityViolationException("Unique constraint violation");
        when(attachmentRepository.save(any(TicketAttachment.class))).thenThrow(dbException);

        // And S3 deletion during compensation also throws an exception (e.g. MinIO network error)
        doThrow(new RuntimeException("MinIO connection reset during deleteFile"))
                .when(storageService).deleteFile(anyString());

        // The thrown exception must STILL be the original database exception, not the delete exception
        DataIntegrityViolationException thrown = assertThrows(DataIntegrityViolationException.class, () ->
                attachmentService.processAndStoreAttachments(ticketAlice, new MultipartFile[]{file}, requesterAlice)
        );

        assertSame(dbException, thrown, "Original database exception must be preserved and rethrown");
    }

    @Test
    @DisplayName("5. Authorized users can download attachments (F-06)")
    void testAuthorizedUsersCanDownloadAttachments() {
        TicketAttachment attachment = new TicketAttachment(
                ticketAlice, "doc.png", "tickets/DOS-20261105-0001/doc.png",
                "image/png", 100L, "hash", AttachmentScanStatus.CLEAN, requesterAlice
        );
        attachment.setId(501L);

        // Case A: Owner (Alice) accesses own ticket attachment
        UserPrincipal alicePrincipal = UserPrincipal.fromUser(requesterAlice);
        when(userContext.getCurrentUser()).thenReturn(Optional.of(alicePrincipal));
        when(userContext.hasRole(anyString())).thenReturn(false);

        assertDoesNotThrow(() -> attachmentService.validateAttachmentAccess(attachment));

        // Case B: Support Agent accesses attachment
        User agentUser = new User("agent", "hash", "EMP-AGENT", "Agent User", "agent@example.com",
                "IT", "HQ", "Support", "mgr", Set.of(Role.ROLE_SUPPORT_AGENT));
        agentUser.setId(201L);
        UserPrincipal agentPrincipal = UserPrincipal.fromUser(agentUser);
        when(userContext.getCurrentUser()).thenReturn(Optional.of(agentPrincipal));
        when(userContext.hasRole("ROLE_SUPPORT_AGENT")).thenReturn(true);

        assertDoesNotThrow(() -> attachmentService.validateAttachmentAccess(attachment));

        // Case C: Administrator accesses attachment
        User adminUser = new User("admin", "hash", "EMP-ADMIN", "Admin User", "admin@example.com",
                "IT", "HQ", "Admin", "mgr", Set.of(Role.ROLE_ADMINISTRATOR));
        adminUser.setId(301L);
        UserPrincipal adminPrincipal = UserPrincipal.fromUser(adminUser);
        when(userContext.getCurrentUser()).thenReturn(Optional.of(adminPrincipal));
        when(userContext.hasRole("ROLE_ADMINISTRATOR")).thenReturn(true);

        assertDoesNotThrow(() -> attachmentService.validateAttachmentAccess(attachment));
    }

    @Test
    @DisplayName("6. Unauthorized users cannot download another user's attachments (F-06)")
    void testUnauthorizedUserCannotDownloadAnotherUsersAttachments() {
        TicketAttachment attachment = new TicketAttachment(
                ticketAlice, "private_evidence.png", "tickets/DOS-20261105-0001/private.png",
                "image/png", 100L, "hash", AttachmentScanStatus.CLEAN, requesterAlice
        );
        attachment.setId(502L);

        // Requester Bob tries to access Alice's attachment
        UserPrincipal bobPrincipal = UserPrincipal.fromUser(requesterBob);
        when(userContext.getCurrentUser()).thenReturn(Optional.of(bobPrincipal));
        when(userContext.hasRole("ROLE_ADMINISTRATOR")).thenReturn(false);
        when(userContext.hasRole("ROLE_SUPPORT_AGENT")).thenReturn(false);
        when(userContext.hasRole("ROLE_RESOLVER")).thenReturn(false);

        BusinessException ex = assertThrows(BusinessException.class, () ->
                attachmentService.validateAttachmentAccess(attachment)
        );

        assertEquals(ErrorCode.ACCESS_DENIED, ex.getErrorCode());
        assertTrue(ex.getMessage().contains("Access denied"));
    }
}
