package com.enterprise.assistant.rag;

import java.util.List;

public record RagQueryResponse(String answer, List<Citation> citations) {
    public record Citation(
            String documentTitle,
            int pageNumber,
            long chunkId,
            long documentId,
            String sourcePath,
            double relevanceScore,
            String excerpt) {
        public Citation(String documentTitle, int pageNumber, long chunkId) {
            this(documentTitle, pageNumber, chunkId, 0L, null, 0.0, "");
        }
    }
}
