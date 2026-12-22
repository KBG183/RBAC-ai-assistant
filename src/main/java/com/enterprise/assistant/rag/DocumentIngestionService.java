package com.enterprise.assistant.rag;

import com.enterprise.assistant.ai.AiProperties;
import com.enterprise.assistant.ai.EmbeddingClient;
import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

@Service
public class DocumentIngestionService {
    private final EmbeddingClient embeddings;
    private final RagChunkRepository repository;
    private final TransactionOperations transactionOperations;
    private final AuditLogRepository auditLogs;
    private final AiProperties aiProperties;

    public DocumentIngestionService(
            EmbeddingClient embeddings,
            RagChunkRepository repository,
            TransactionOperations transactionOperations,
            AuditLogRepository auditLogs,
            AiProperties aiProperties) {
        this.embeddings = Objects.requireNonNull(embeddings, "embeddings is required");
        this.repository = Objects.requireNonNull(repository, "repository is required");
        this.transactionOperations = Objects.requireNonNull(transactionOperations, "transactionOperations is required");
        this.auditLogs = Objects.requireNonNull(auditLogs, "auditLogs is required");
        this.aiProperties = Objects.requireNonNull(aiProperties, "aiProperties is required");
    }

    public record Chunk(int pageNumber, String content) {
        public Chunk {
            if (pageNumber < 1 || content == null || content.isBlank()) {
                throw new IllegalArgumentException("Each chunk requires a positive page number and content.");
            }
        }
    }

    /**
     * Computes embeddings outside the database transaction, then atomically persists the document,
     * all chunks, and the success audit log inside a single transaction.
     */
    public long ingestAndAudit(
            String title,
            String sourcePath,
            String allowedDept,
            int minRoleLevel,
            List<Chunk> chunks,
            AssistantUserPrincipal actor,
            long startedNanos) {
        validateActor(actor);
        if (title == null || title.isBlank() || sourcePath == null || sourcePath.isBlank()
                || allowedDept == null || allowedDept.isBlank()) {
            throw new IllegalArgumentException("Document title, sourcePath, and allowedDept are required.");
        }
        if (minRoleLevel < 0) {
            throw new IllegalArgumentException("Minimum role level must be non-negative.");
        }
        if (chunks == null || chunks.isEmpty()) {
            throw new IllegalArgumentException("A document requires at least one chunk.");
        }

        // Perform external embedding HTTP I/O before opening the database transaction.
        int expectedDimensions = aiProperties.embeddingDimensions();
        List<float[]> vectors = new ArrayList<>(chunks.size());
        for (Chunk chunk : chunks) {
            float[] vector;
            try {
                vector = embeddings.embed(chunk.content());
            } catch (RuntimeException ex) {
                throw new EmbeddingCallException("Embedding generation failed.", ex);
            }
            validateVector(vector, expectedDimensions);
            vectors.add(vector);
        }

        Long documentId = transactionOperations.execute(status -> {
            long id = repository.saveDocument(title, sourcePath, allowedDept, minRoleLevel);
            for (int index = 0; index < chunks.size(); index++) {
                Chunk chunk = chunks.get(index);
                repository.saveChunk(id, index, chunk.pageNumber(), chunk.content(), allowedDept,
                        minRoleLevel, vectors.get(index));
            }
            long latencyMs = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos));
            auditLogs.insert(
                    actor.userId(),
                    actor.username(),
                    actor.deptCode(),
                    actor.roleLevel(),
                    "DOCUMENT_UPLOAD:docId=" + id + ",chunks=" + chunks.size(),
                    List.of(),
                    "[OK] " + allowedDept + ":" + minRoleLevel,
                    aiProperties.provider(),
                    aiProperties.embeddingModel(),
                    latencyMs);
            return id;
        });
        if (documentId == null) {
            throw new IllegalStateException("Failed to persist document inside transaction.");
        }
        return documentId;
    }

    static void validateActor(AssistantUserPrincipal actor) {
        if (actor == null || actor.userId() == null
                || actor.username() == null || actor.username().isBlank()
                || actor.deptCode() == null || actor.deptCode().isBlank()
                || actor.roleLevel() < 0) {
            throw new IllegalArgumentException("Valid authenticated principal is required.");
        }
    }

    private static void validateVector(float[] vector, int expectedDimensions) {
        if (vector == null || vector.length == 0) {
            throw new EmbeddingValidationException("Embedding vector must not be null or empty.");
        }
        if (expectedDimensions > 0 && vector.length != expectedDimensions) {
            throw new EmbeddingValidationException(
                    "Embedding vector dimension mismatch: expected " + expectedDimensions + ", got " + vector.length + ".");
        }
        double normSquared = 0.0;
        for (float coordinate : vector) {
            if (!Float.isFinite(coordinate)) {
                throw new EmbeddingValidationException("Embedding coordinates must be finite.");
            }
            normSquared += (double) coordinate * (double) coordinate;
        }
        if (normSquared == 0.0) {
            throw new EmbeddingValidationException("Embedding vector must not be a zero vector.");
        }
    }

    static class EmbeddingCallException extends RuntimeException {
        EmbeddingCallException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    static class EmbeddingValidationException extends IllegalStateException {
        EmbeddingValidationException(String message) {
            super(message);
        }
    }
}
