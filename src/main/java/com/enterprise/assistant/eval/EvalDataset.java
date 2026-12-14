package com.enterprise.assistant.eval;

import java.util.List;

public record EvalDataset(
        String version,
        List<EvalDatasetCase> cases) {
}
