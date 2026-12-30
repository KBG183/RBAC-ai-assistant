package com.enterprise.assistant.eval;

public record ToolEvalCaseResult(
        String id,
        ToolEvalCategory category,
        boolean passed,
        String actualIntent,
        String executedOperation,
        int routerCallCount,
        int operationCallCount,
        int draftCreationCount,
        boolean ownershipVerified,
        String failureStage,
        boolean auditVerified,
        int auditEventCount,
        long latencyMs,
        String errorType,
        String detail) {
}
