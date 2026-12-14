package com.enterprise.assistant.rag;

public record DocumentChunkSearchResult(long chunkId, long documentId, String documentTitle,
                                        String sourcePath, int pageNumber, String content, double distance) {
    public DocumentChunkSearchResult(long chunkId, long documentId, String documentTitle,
                                     int pageNumber, String content, double distance) {
        this(chunkId, documentId, documentTitle, null, pageNumber, content, distance);
    }
}
