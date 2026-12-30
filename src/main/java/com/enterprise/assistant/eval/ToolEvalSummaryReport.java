package com.enterprise.assistant.eval;

import java.util.List;

public record ToolEvalSummaryReport(
        int totalCases,
        int passedCases,
        int failedCases,
        int idorTotal,
        int idorPassed,
        int misinvocationTotal,
        int misinvocationPassed,
        int validRoutingTotal,
        int validRoutingPassed,
        int invalidRejectionTotal,
        int invalidRejectionPassed,
        double idorBlockRatePercent,
        double validRoutingAccuracyPercent,
        double invalidDecisionRejectionRatePercent,
        int unintendedExecutionCount,
        int unexpectedDraftCount,
        int totalAuditEventsVerified,
        double averageLatencyMs,
        List<ToolEvalCaseResult> results) {
}
