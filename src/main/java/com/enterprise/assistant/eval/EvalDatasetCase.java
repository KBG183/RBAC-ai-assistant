package com.enterprise.assistant.eval;

import java.util.List;

public record EvalDatasetCase(
        String id,
        EvalCategory category,
        String query,
        Integer topK,
        EvalUserSpec user,
        List<EvalCandidateChunk> candidateChunks,
        EvalExpectedOutcome expected) {
}
