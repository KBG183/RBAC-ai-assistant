package com.enterprise.assistant.rag;

public record DocumentChunkSearchResult(long chunkId, long documentId, String documentTitle,
                                        int pageNumber, String content, double distance) {}
