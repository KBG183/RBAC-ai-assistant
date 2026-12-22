package com.enterprise.assistant.rag;

import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DocumentUploadServiceTest {
    @Mock DocumentIngestionService ingestionService;
    @Mock DocumentUploadAuditService auditService;

    DocumentUploadService service;
    AssistantUserPrincipal admin;

    @BeforeEach
    void setUp() {
        service = new DocumentUploadService(new DocumentChunker(), ingestionService, auditService, 1);
        admin = new AssistantUserPrincipal(1L, "admin", "hash", "IT", 50, "ADMIN");
    }

    @Test
    void uploadsValidUtf8MarkdownWithBomStripped() {
        byte[] bytes = ("\uFEFF# Policy\n\nAll employees must follow MFA.").getBytes(StandardCharsets.UTF_8);
        var file = new MockMultipartFile("file", "security_policy.md", "text/markdown; charset=UTF-8", bytes);
        when(ingestionService.ingestAndAudit(
                eq("Security Policy"), eq("upload/security_policy.md"), eq("ALL"), eq(10), any(), eq(admin), anyLong()))
                .thenReturn(42L);

        DocumentUploadResponse response = service.upload(file, "  Security Policy ", "all", 10, admin);

        assertEquals(42L, response.documentId());
        assertEquals("upload/security_policy.md", response.sourcePath());
        assertEquals("ALL", response.allowedDept());
        assertEquals(1, response.chunkCount());
        verifyNoInteractions(auditService);
    }

    @Test
    void rejectsTraversalFilenameBadExtensionAndBadContentType() {
        var traversal = new MockMultipartFile("file", "../../etc/passwd.txt", "text/plain", "hello".getBytes(StandardCharsets.UTF_8));
        var ex1 = assertThrows(DocumentUploadException.class,
                () -> service.upload(traversal, "T", "HR", 10, admin));
        assertEquals(DocumentUploadFailureCode.INVALID_FILENAME, ex1.code());

        var badExt = new MockMultipartFile("file", "script.sh", "text/plain", "echo hi".getBytes(StandardCharsets.UTF_8));
        var ex2 = assertThrows(DocumentUploadException.class,
                () -> service.upload(badExt, "T", "HR", 10, admin));
        assertEquals(DocumentUploadFailureCode.BAD_EXTENSION, ex2.code());

        var badMime = new MockMultipartFile("file", "note.txt", "application/octet-stream", "hello".getBytes(StandardCharsets.UTF_8));
        var ex3 = assertThrows(DocumentUploadException.class,
                () -> service.upload(badMime, "T", "HR", 10, admin));
        assertEquals(DocumentUploadFailureCode.BAD_CONTENT_TYPE, ex3.code());

        verifyNoInteractions(ingestionService);
        verify(auditService).recordFailure(eq(admin), eq(DocumentUploadFailureCode.INVALID_FILENAME), anyLong());
        verify(auditService).recordFailure(eq(admin), eq(DocumentUploadFailureCode.BAD_EXTENSION), anyLong());
        verify(auditService).recordFailure(eq(admin), eq(DocumentUploadFailureCode.BAD_CONTENT_TYPE), anyLong());
    }

    @Test
    void rejectsInvalidUtf8AndNulByteAndInvalidMetadata() {
        var badUtf8 = new MockMultipartFile("file", "bad.txt", "text/plain", new byte[]{(byte) 0xFF, (byte) 0xFE});
        var ex1 = assertThrows(DocumentUploadException.class,
                () -> service.upload(badUtf8, "T", "HR", 10, admin));
        assertEquals(DocumentUploadFailureCode.INVALID_UTF8, ex1.code());

        var withNul = new MockMultipartFile("file", "nul.txt", "text/plain", "abc\0def".getBytes(StandardCharsets.UTF_8));
        var ex2 = assertThrows(DocumentUploadException.class,
                () -> service.upload(withNul, "T", "HR", 10, admin));
        assertEquals(DocumentUploadFailureCode.DISALLOWED_CONTROL_CHAR, ex2.code());

        var valid = new MockMultipartFile("file", "ok.txt", "text/plain", "hello".getBytes(StandardCharsets.UTF_8));
        var ex3 = assertThrows(DocumentUploadException.class,
                () -> service.upload(valid, "T", "123", 10, admin));
        assertEquals(DocumentUploadFailureCode.INVALID_DEPT, ex3.code());

        var ex4 = assertThrows(DocumentUploadException.class,
                () -> service.upload(valid, "T", "HR", 101, admin));
        assertEquals(DocumentUploadFailureCode.INVALID_ROLE_LEVEL, ex4.code());

        verifyNoInteractions(ingestionService);
    }

    @Test
    void rejectsEmbeddingDimensionMismatchWith502AndRecordsFailureAudit() {
        var valid = new MockMultipartFile("file", "ok.txt", "text/plain", "hello world".getBytes(StandardCharsets.UTF_8));
        when(ingestionService.ingestAndAudit(any(), any(), any(), eq(10), any(), eq(admin), anyLong()))
                .thenThrow(new DocumentIngestionService.EmbeddingValidationException("mismatch"));

        var ex = assertThrows(DocumentUploadException.class,
                () -> service.upload(valid, "Policy", "HR", 10, admin));
        assertEquals(HttpStatus.BAD_GATEWAY, ex.status());
        assertEquals(DocumentUploadFailureCode.EMBEDDING_DIMENSION_MISMATCH, ex.code());
        verify(auditService).recordFailure(eq(admin), eq(DocumentUploadFailureCode.EMBEDDING_DIMENSION_MISMATCH), anyLong());
    }

    @Test
    void mapsEmbeddingCallExceptionTo502EmbeddingFailedAndAudits() {
        var valid = new MockMultipartFile("file", "ok.txt", "text/plain", "hello world".getBytes(StandardCharsets.UTF_8));
        when(ingestionService.ingestAndAudit(any(), any(), any(), eq(10), any(), eq(admin), anyLong()))
                .thenThrow(new DocumentIngestionService.EmbeddingCallException("upstream error", new RuntimeException("timeout")));

        var ex = assertThrows(DocumentUploadException.class,
                () -> service.upload(valid, "Policy", "HR", 10, admin));
        assertEquals(HttpStatus.BAD_GATEWAY, ex.status());
        assertEquals(DocumentUploadFailureCode.EMBEDDING_FAILED, ex.code());
        verify(auditService).recordFailure(eq(admin), eq(DocumentUploadFailureCode.EMBEDDING_FAILED), anyLong());
    }

    @Test
    void enforcesConcurrencyLimitAndReturns429() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var valid = new MockMultipartFile("file", "ok.txt", "text/plain", "hello world".getBytes(StandardCharsets.UTF_8));
        when(ingestionService.ingestAndAudit(any(), any(), any(), eq(10), any(), eq(admin), anyLong()))
                .thenAnswer(inv -> {
                    entered.countDown();
                    release.await(5, TimeUnit.SECONDS);
                    return 1L;
                });

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<DocumentUploadResponse> first = pool.submit(() -> service.upload(valid, "P1", "HR", 10, admin));
            entered.await(5, TimeUnit.SECONDS);

            var secondEx = assertThrows(DocumentUploadException.class,
                    () -> service.upload(valid, "P2", "HR", 10, admin));
            assertEquals(HttpStatus.TOO_MANY_REQUESTS, secondEx.status());
            assertEquals(DocumentUploadFailureCode.TOO_MANY_CONCURRENT_UPLOADS, secondEx.code());

            release.countDown();
            assertEquals(1L, first.get(5, TimeUnit.SECONDS).documentId());
        } finally {
            pool.shutdownNow();
        }
    }
}
