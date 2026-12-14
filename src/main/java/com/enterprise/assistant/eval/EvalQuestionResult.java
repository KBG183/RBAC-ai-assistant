package com.enterprise.assistant.eval;

public record EvalQuestionResult(
        String id,
        EvalCategory category,
        boolean passed,
        int citationCount,
        long latencyMs,
        String errorType,
        String detail) {
}
