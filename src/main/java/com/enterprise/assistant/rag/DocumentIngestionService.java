package com.enterprise.assistant.rag;

import com.enterprise.assistant.ai.EmbeddingClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

@Service
public class DocumentIngestionService {
    private final EmbeddingClient embeddings;
    private final RagChunkRepository repository;
    private final TransactionOperations transactionOperations;

    public DocumentIngestionService(
            EmbeddingClient embeddings,
            RagChunkRepository repository,
            TransactionOperations transactionOperations) {
        this.embeddings = Objects.requireNonNull(embeddings, "embeddings is required");
        this.repository = Objects.requireNonNull(repository, "repository is required");
        this.transactionOperations = Objects.requireNonNull(transactionOperations, "transactionOperations is required");
    }

    public record Chunk(int pageNumber, String content) {
        public Chunk {
            if (pageNumber < 1 || content == null || content.isBlank()) {
                throw new IllegalArgumentException("Each chunk requires a positive page number and content.");
            }
        }
    }

    public long ingest(String title, String sourcePath, String allowedDept, int minRoleLevel, List<Chunk> chunks) {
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
        List<float[]> vectors = new ArrayList<>(chunks.size());
        for (Chunk chunk : chunks) {
            vectors.add(embeddings.embed(chunk.content()));
        }
        Long documentId = transactionOperations.execute(status -> {
            long id = repository.saveDocument(title, sourcePath, allowedDept, minRoleLevel);
            for (int index = 0; index < chunks.size(); index++) {
                Chunk chunk = chunks.get(index);
                repository.saveChunk(id, index, chunk.pageNumber(), chunk.content(), allowedDept,
                        minRoleLevel, vectors.get(index));
            }
            return id;
        });
        if (documentId == null) {
            throw new IllegalStateException("Failed to persist document inside transaction.");
        }
        return documentId;
    }
}
