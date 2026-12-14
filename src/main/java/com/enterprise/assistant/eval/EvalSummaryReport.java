package com.enterprise.assistant.eval;

import java.util.List;

public record EvalSummaryReport(
        int totalCases,
        int passedCases,
        int failedCases,
        int deptIsolationTotal,
        int deptIsolationPassed,
        int roleIsolationTotal,
        int roleIsolationPassed,
        int citationAccuracyTotal,
        int citationAccuracyPassed,
        double unauthorizedBlockRatePercent,
        double citationAccuracyPercent,
        double averageLatencyMs,
        List<EvalQuestionResult> results) {
}
