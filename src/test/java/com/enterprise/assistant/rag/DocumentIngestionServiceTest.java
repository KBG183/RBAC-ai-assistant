package com.enterprise.assistant.rag;

import com.enterprise.assistant.ai.EmbeddingClient;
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
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DocumentIngestionServiceTest {
    @Mock EmbeddingClient embeddings;
    @Mock RagChunkRepository repository;

    TransactionOperations transactionOperations;
    DocumentIngestionService service;

    @BeforeEach
    void setUp() {
        transactionOperations = spy(TransactionOperations.withoutTransaction());
        service = new DocumentIngestionService(embeddings, repository, transactionOperations);
    }

    @Test
    void rejectsBlankMetadataOrNegativeRoleLevel() {
        var chunks = List.of(new DocumentIngestionService.Chunk(1, "Valid content"));

        assertThrows(IllegalArgumentException.class,
                () -> service.ingest(" ", "/docs/a.md", "HR", 10, chunks));
        assertThrows(IllegalArgumentException.class,
                () -> service.ingest("Policy", "/docs/a.md", " ", 10, chunks));
        assertThrows(IllegalArgumentException.class,
                () -> service.ingest("Policy", "/docs/a.md", "HR", -1, chunks));
        verifyNoInteractions(embeddings, repository);
    }

    @Test
    void computesEmbeddingsBeforeOpeningDatabaseTransaction() {
        var chunks = List.of(
                new DocumentIngestionService.Chunk(1, "Chunk one"),
                new DocumentIngestionService.Chunk(2, "Chunk two"));
        float[] v1 = {0.1f};
        float[] v2 = {0.2f};
        when(embeddings.embed("Chunk one")).thenReturn(v1);
        when(embeddings.embed("Chunk two")).thenReturn(v2);
        when(repository.saveDocument("Policy", "/docs/p.md", "HR", 10)).thenReturn(99L);

        long docId = service.ingest("Policy", "/docs/p.md", "HR", 10, chunks);

        assertEquals(99L, docId);
        InOrder order = inOrder(embeddings, transactionOperations, repository);
        order.verify(embeddings).embed("Chunk one");
        order.verify(embeddings).embed("Chunk two");
        order.verify(transactionOperations).execute(any(TransactionCallback.class));
        order.verify(repository).saveDocument("Policy", "/docs/p.md", "HR", 10);
        order.verify(repository).saveChunk(99L, 0, 1, "Chunk one", "HR", 10, v1);
        order.verify(repository).saveChunk(99L, 1, 2, "Chunk two", "HR", 10, v2);
    }
}
