package com.enterprise.assistant.eval;

public record ToolEvalCase(
        String id,
        ToolEvalCategory category,
        String mode,
        String query,
        EvalUserSpec user,
        Long targetUserId,
        String personalOperation,
        String simulatedRouterOutput,
        String expectedIntent,
        String expectedException,
        String expectedFailureStage,
        boolean expectRouterCalled,
        boolean expectOperationCalled,
        boolean expectDraftCreated,
        String expectedAuditActionPrefix,
        String expectedAuditResultPrefix) {
}
