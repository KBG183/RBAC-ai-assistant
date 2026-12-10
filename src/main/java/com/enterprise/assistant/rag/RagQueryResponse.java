package com.enterprise.assistant.rag;

import java.util.List;

public record RagQueryResponse(String answer, List<Citation> citations) {
    public record Citation(String documentTitle, int pageNumber, long chunkId) {}
}
