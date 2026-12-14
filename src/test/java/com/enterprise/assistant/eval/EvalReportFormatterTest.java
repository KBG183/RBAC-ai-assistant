package com.enterprise.assistant.eval;

import com.enterprise.assistant.eval.EvalReportFormatter.EvalRunMetadata;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvalReportFormatterTest {

    private final EvalReportFormatter formatter = new EvalReportFormatter();

    @Test
    void formatsDeterministicJsonAndEscapesMarkdownPipesAndBackticks() {
        EvalSummaryReport report = new EvalSummaryReport(
                1, 1, 0,
                0, 0, 0, 0, 1, 1,
                100.0, 100.0, 2.5,
                List.of(new EvalQuestionResult(
                        "CITE|01",
                        EvalCategory.CITATION_ACCURACY,
                        true,
                        1,
                        2L,
                        null,
                        "Matched `doc` | page 12")));

        EvalRunMetadata metadata = new EvalRunMetadata(
                "in-memory-rbac",
                false,
                false,
                false,
                "deterministic stub");

        String json1 = formatter.toJson(report, metadata);
        String json2 = formatter.toJson(report, metadata);
        assertEquals(json1, json2);
        assertTrue(json1.contains("\"productionRepositoryVerified\" : false"));

        String md = formatter.toMarkdown(report, metadata);
        assertTrue(md.contains("CITE\\|01"));
        assertTrue(md.contains("Matched \\`doc\\` \\| page 12"));
    }
}
