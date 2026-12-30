package com.enterprise.assistant.eval;

import java.util.List;

public record ToolEvalDataset(
        String version,
        List<ToolEvalCase> cases) {
}
