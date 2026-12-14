package com.enterprise.assistant.eval;

public record EvalExpectedOutcome(
        Boolean authorized,
        String documentTitle,
        Integer pageNumber,
        Long chunkId,
        Integer minCitations) {
}
