package com.enterprise.assistant.rag;

import com.enterprise.assistant.ai.AiProperties;
import com.enterprise.assistant.ai.EmbeddingClient;
import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DocumentIngestionServiceTest {
    @Mock EmbeddingClient embeddings;
    @Mock RagChunkRepository repository;
    @Mock AuditLogRepository auditLogs;

    TransactionOperations transactionOperations;
    DocumentIngestionService service;
    AssistantUserPrincipal actor;

    @BeforeEach
    void setUp() {
        transactionOperations = spy(TransactionOperations.withoutTransaction());
        AiProperties aiProps = new AiProperties("ollama", "http://localhost:11434/v1", "ollama", "qwen", "bge-m3", 2);
        service = new DocumentIngestionService(embeddings, repository, transactionOperations, auditLogs, aiProps);
        actor = new AssistantUserPrincipal(1L, "admin", "hash", "IT", 50, "ADMIN");
    }

    @Test
    void rejectsBlankMetadataNegativeRoleLevelAndInvalidActor() {
        var chunks = List.of(new DocumentIngestionService.Chunk(1, "Valid content"));
        var badActor = new AssistantUserPrincipal(null, "admin", "hash", " ", -1, "ADMIN");

        assertThrows(IllegalArgumentException.class,
                () -> service.ingestAndAudit(" ", "/docs/a.md", "HR", 10, chunks, actor, System.nanoTime()));
        assertThrows(IllegalArgumentException.class,
                () -> service.ingestAndAudit("Policy", "/docs/a.md", " ", 10, chunks, actor, System.nanoTime()));
        assertThrows(IllegalArgumentException.class,
                () -> service.ingestAndAudit("Policy", "/docs/a.md", "HR", -1, chunks, actor, System.nanoTime()));
        assertThrows(IllegalArgumentException.class,
                () -> service.ingestAndAudit("Policy", "/docs/a.md", "HR", 10, chunks, badActor, System.nanoTime()));
        verifyNoInteractions(embeddings, repository, auditLogs);
    }

    @Test
    void computesEmbeddingsBeforeOpeningDatabaseTransaction() {
        var chunks = List.of(
                new DocumentIngestionService.Chunk(1, "Chunk one"),
                new DocumentIngestionService.Chunk(2, "Chunk two"));
        float[] v1 = {0.1f, 0.3f};
        float[] v2 = {0.2f, 0.4f};
        when(embeddings.embed("Chunk one")).thenReturn(v1);
        when(embeddings.embed("Chunk two")).thenReturn(v2);
        when(repository.saveDocument("Policy", "/docs/p.md", "HR", 10)).thenReturn(99L);

        long docId = service.ingestAndAudit("Policy", "/docs/p.md", "HR", 10, chunks, actor, System.nanoTime());

        assertEquals(99L, docId);
        InOrder order = inOrder(embeddings, transactionOperations, repository, auditLogs);
        order.verify(embeddings).embed("Chunk one");
        order.verify(embeddings).embed("Chunk two");
        order.verify(transactionOperations).execute(any(TransactionCallback.class));
        order.verify(repository).saveDocument("Policy", "/docs/p.md", "HR", 10);
        order.verify(repository).saveChunk(99L, 0, 1, "Chunk one", "HR", 10, v1);
        order.verify(repository).saveChunk(99L, 1, 2, "Chunk two", "HR", 10, v2);
        order.verify(auditLogs).insert(
                eq(1L), eq("admin"), eq("IT"), eq(50),
                eq("DOCUMENT_UPLOAD:docId=99,chunks=2"), eq(List.of()),
                eq("[OK] HR:10"), eq("ollama"), eq("bge-m3"), anyLong());
    }

    @Test
    void embeddingFailureWrapsAsEmbeddingCallExceptionBeforeOpeningTransaction() {
        var chunks = List.of(
                new DocumentIngestionService.Chunk(1, "Chunk one"),
                new DocumentIngestionService.Chunk(2, "Chunk two"));
        when(embeddings.embed("Chunk one")).thenReturn(new float[]{0.1f, 0.2f});
        when(embeddings.embed("Chunk two")).thenThrow(new RuntimeException("Embedding upstream down"));

        assertThrows(DocumentIngestionService.EmbeddingCallException.class,
                () -> service.ingestAndAudit("Policy", "upload/p.md", "HR", 10, chunks, actor, System.nanoTime()));

        verifyNoInteractions(transactionOperations, repository, auditLogs);
    }

    @Test
    void rejectsDimensionMismatchNonFiniteAndZeroVectorsBeforeDatabaseWrite() {
        var chunks = List.of(new DocumentIngestionService.Chunk(1, "Chunk one"));

        when(embeddings.embed("Chunk one")).thenReturn(new float[]{0.1f});
        assertThrows(DocumentIngestionService.EmbeddingValidationException.class,
                () -> service.ingestAndAudit("Policy", "upload/p.md", "HR", 10, chunks, actor, System.nanoTime()));

        when(embeddings.embed("Chunk one")).thenReturn(new float[]{Float.NaN, 0.1f});
        assertThrows(DocumentIngestionService.EmbeddingValidationException.class,
                () -> service.ingestAndAudit("Policy", "upload/p.md", "HR", 10, chunks, actor, System.nanoTime()));

        when(embeddings.embed("Chunk one")).thenReturn(new float[]{0.0f, 0.0f});
        assertThrows(DocumentIngestionService.EmbeddingValidationException.class,
                () -> service.ingestAndAudit("Policy", "upload/p.md", "HR", 10, chunks, actor, System.nanoTime()));

        verifyNoInteractions(transactionOperations, repository, auditLogs);
    }

    @Test
    void successAuditInsertFailurePropagatesSoTransactionCanRollBack() {
        var chunks = List.of(new DocumentIngestionService.Chunk(1, "Chunk one"));
        when(embeddings.embed("Chunk one")).thenReturn(new float[]{0.1f, 0.2f});
        when(repository.saveDocument("Policy", "upload/p.md", "HR", 10)).thenReturn(77L);
        doThrow(new RuntimeException("audit DB down")).when(auditLogs).insert(
                any(), any(), any(), eq(50), any(), any(), any(), any(), any(), anyLong());

        assertThrows(RuntimeException.class,
                () -> service.ingestAndAudit("Policy", "upload/p.md", "HR", 10, chunks, actor, System.nanoTime()));
        verify(repository).saveChunk(eq(77L), eq(0), eq(1), eq("Chunk one"), eq("HR"), eq(10), any());
    }
}
