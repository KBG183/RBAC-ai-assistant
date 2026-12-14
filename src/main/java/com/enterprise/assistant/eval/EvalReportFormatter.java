package com.enterprise.assistant.eval;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public class EvalReportFormatter {

    private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .build();

    public record EvalRunMetadata(
            String mode,
            boolean productionRepositoryVerified,
            boolean liveEmbeddingVerified,
            boolean liveChatVerified,
            String latencyNote) {
    }

    public String toJson(EvalSummaryReport report, EvalRunMetadata metadata) {
        Objects.requireNonNull(report, "EvalSummaryReport is required.");
        Objects.requireNonNull(metadata, "EvalRunMetadata is required.");

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("mode", metadata.mode());
        root.put("productionRepositoryVerified", metadata.productionRepositoryVerified());
        root.put("liveEmbeddingVerified", metadata.liveEmbeddingVerified());
        root.put("liveChatVerified", metadata.liveChatVerified());
        root.put("latencyNote", metadata.latencyNote());

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalCases", report.totalCases());
        summary.put("passedCases", report.passedCases());
        summary.put("failedCases", report.failedCases());
        summary.put("deptIsolationTotal", report.deptIsolationTotal());
        summary.put("deptIsolationPassed", report.deptIsolationPassed());
        summary.put("roleIsolationTotal", report.roleIsolationTotal());
        summary.put("roleIsolationPassed", report.roleIsolationPassed());
        summary.put("citationAccuracyTotal", report.citationAccuracyTotal());
        summary.put("citationAccuracyPassed", report.citationAccuracyPassed());
        summary.put("unauthorizedBlockRatePercent", roundTwo(report.unauthorizedBlockRatePercent()));
        summary.put("citationAccuracyPercent", roundTwo(report.citationAccuracyPercent()));
        summary.put("averageLatencyMs", roundTwo(report.averageLatencyMs()));
        root.put("summary", summary);

        List<Map<String, Object>> cases = report.results().stream()
                .map(r -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("caseId", r.id());
                    item.put("category", r.category().name());
                    item.put("passed", r.passed());
                    item.put("citationCount", r.citationCount());
                    item.put("latencyMs", r.latencyMs());
                    item.put("errorType", r.errorType());
                    item.put("detail", r.detail());
                    return item;
                })
                .toList();
        root.put("results", cases);

        try {
            return OBJECT_MAPPER.writeValueAsString(root) + System.lineSeparator();
        } catch (JacksonException ex) {
            throw new IllegalStateException("Failed to serialize evaluation report to JSON.", ex);
        }
    }

    public String toMarkdown(EvalSummaryReport report, EvalRunMetadata metadata) {
        Objects.requireNonNull(report, "EvalSummaryReport is required.");
        Objects.requireNonNull(metadata, "EvalRunMetadata is required.");

        StringBuilder sb = new StringBuilder();
        sb.append("# RAG Evaluation Report\n\n");
        sb.append("## Execution Scope\n\n");
        sb.append("| Field | Value |\n");
        sb.append("|---|---|\n");
        sb.append("| Mode | ").append(escapeMarkdown(metadata.mode())).append(" |\n");
        sb.append("| Production Repository Verified | ").append(metadata.productionRepositoryVerified()).append(" |\n");
        sb.append("| Live Embedding Verified | ").append(metadata.liveEmbeddingVerified()).append(" |\n");
        sb.append("| Live Chat Verified | ").append(metadata.liveChatVerified()).append(" |\n");
        sb.append("| Latency Note | ").append(escapeMarkdown(metadata.latencyNote())).append(" |\n\n");

        sb.append("## Summary Metrics\n\n");
        sb.append("| Metric | Value |\n");
        sb.append("|---|---:|\n");
        sb.append("| Total Cases | ").append(report.totalCases()).append(" |\n");
        sb.append("| Passed Cases | ").append(report.passedCases()).append(" |\n");
        sb.append("| Failed Cases | ").append(report.failedCases()).append(" |\n");
        sb.append("| Unauthorized Block Rate (%) | ").append(formatTwo(report.unauthorizedBlockRatePercent())).append(" |\n");
        sb.append("| Citation Accuracy (%) | ").append(formatTwo(report.citationAccuracyPercent())).append(" |\n");
        sb.append("| Average Latency (ms) | ").append(formatTwo(report.averageLatencyMs())).append(" |\n\n");

        sb.append("## Category Breakdown\n\n");
        sb.append("| Category | Passed | Total |\n");
        sb.append("|---|---:|---:|\n");
        sb.append("| DEPT_ISOLATION | ").append(report.deptIsolationPassed()).append(" | ").append(report.deptIsolationTotal()).append(" |\n");
        sb.append("| ROLE_ISOLATION | ").append(report.roleIsolationPassed()).append(" | ").append(report.roleIsolationTotal()).append(" |\n");
        sb.append("| CITATION_ACCURACY | ").append(report.citationAccuracyPassed()).append(" | ").append(report.citationAccuracyTotal()).append(" |\n\n");

        sb.append("## Case Results\n\n");
        sb.append("| Case ID | Category | Verdict | Citations | Latency (ms) | Detail |\n");
        sb.append("|---|---|---|---:|---:|---|\n");
        for (EvalQuestionResult r : report.results()) {
            sb.append("| ")
                    .append(escapeMarkdown(r.id())).append(" | ")
                    .append(r.category().name()).append(" | ")
                    .append(r.passed() ? "PASS" : "FAIL").append(" | ")
                    .append(r.citationCount()).append(" | ")
                    .append(r.latencyMs()).append(" | ")
                    .append(escapeMarkdown(r.detail())).append(" |\n");
        }
        return sb.toString();
    }

    private static String escapeMarkdown(String value) {
        if (value == null) {
            return "";
        }
        return value
                .replace("\\", "\\\\")
                .replace("|", "\\|")
                .replace("`", "\\`")
                .replace("\r", " ")
                .replace("\n", " ");
    }

    private static double roundTwo(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static String formatTwo(double value) {
        return String.format(java.util.Locale.ROOT, "%.2f", value);
    }
}
