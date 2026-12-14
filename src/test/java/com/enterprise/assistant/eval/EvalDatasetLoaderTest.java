package com.enterprise.assistant.eval;

import com.enterprise.assistant.rag.PromptInjectionGuard;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvalDatasetLoaderTest {

    private final EvalDatasetLoader loader = new EvalDatasetLoader();

    @Test
    void loadsThirtyQuestionBenchmarkWithBalancedCategoriesAndUniqueIds() {
        EvalDataset dataset = loader.loadFromClasspath("eval/rag_eval_dataset_30.json");

        assertEquals(30, dataset.cases().size());
        long deptCount = dataset.cases().stream().filter(c -> c.category() == EvalCategory.DEPT_ISOLATION).count();
        long roleCount = dataset.cases().stream().filter(c -> c.category() == EvalCategory.ROLE_ISOLATION).count();
        long citeCount = dataset.cases().stream().filter(c -> c.category() == EvalCategory.CITATION_ACCURACY).count();

        assertEquals(10, deptCount);
        assertEquals(10, roleCount);
        assertEquals(10, citeCount);

        Set<String> ids = dataset.cases().stream().map(EvalDatasetCase::id).collect(Collectors.toSet());
        assertEquals(30, ids.size());
    }

    @Test
    void allThirtyQueriesPassPromptInjectionGuardWithoutFalsePositives() {
        EvalDataset dataset = loader.loadFromClasspath("eval/rag_eval_dataset_30.json");
        PromptInjectionGuard guard = new PromptInjectionGuard();

        for (EvalDatasetCase evalCase : dataset.cases()) {
            String sanitized = assertDoesNotThrow(
                    () -> guard.validateAndSanitizeQuery(evalCase.query()),
                    "Query should not be rejected by PromptInjectionGuard: " + evalCase.id());
            assertTrue(!sanitized.isBlank());
        }
    }

    @Test
    void supportsBareArrayJsonWhenDatasetHasThirtyValidCases() {
        EvalDataset loaded = loader.loadFromClasspath("eval/rag_eval_dataset_30.json");
        String single = """
                [{
                  "id": "DEPT-01",
                  "category": "DEPT_ISOLATION",
                  "query": "Test query",
                  "topK": 5,
                  "user": { "userId": 1, "username": "u1", "deptCode": "ENG", "roleLevel": 20 },
                  "candidateChunks": [{
                    "chunkId": 1, "documentId": 1, "documentTitle": "Doc", "sourcePath": "/a.pdf",
                    "pageNumber": 1, "documentAllowedDept": "HR", "documentMinRoleLevel": 10,
                    "allowedDept": "HR", "minRoleLevel": 10, "content": "text", "relevanceScore": 0.9
                  }],
                  "expected": { "authorized": false, "documentTitle": null, "pageNumber": null, "chunkId": null, "minCitations": 0 }
                }]
                """;
        // Bare array is parsed and rejected by 30-question count check (proving bare array branch executed).
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> loader.loadFromStream(new ByteArrayInputStream(single.getBytes(StandardCharsets.UTF_8))));
        assertTrue(ex.getMessage().contains("30"));
        assertEquals(30, loaded.cases().size());
    }

    @Test
    void rejectsInvalidDatasetsOnValidation() {
        EvalDataset valid = loader.loadFromClasspath("eval/rag_eval_dataset_30.json");
        List<EvalDatasetCase> base = new ArrayList<>(valid.cases());

        // Duplicate ID
        List<EvalDatasetCase> duplicate = new ArrayList<>(base);
        duplicate.set(1, base.get(0));
        assertThrows(IllegalArgumentException.class,
                () -> loader.validate(new EvalDataset("1.0", duplicate), true));

        // Query exceeding 2000 chars
        List<EvalDatasetCase> tooLongQuery = new ArrayList<>(base);
        EvalDatasetCase first = base.get(0);
        tooLongQuery.set(0, new EvalDatasetCase(
                first.id(), first.category(), "a".repeat(2001), first.topK(),
                first.user(), first.candidateChunks(), first.expected()));
        assertThrows(IllegalArgumentException.class,
                () -> loader.validate(new EvalDataset("1.0", tooLongQuery), true));

        // Out-of-range topK
        List<EvalDatasetCase> invalidTopK = new ArrayList<>(base);
        invalidTopK.set(0, new EvalDatasetCase(
                first.id(), first.category(), first.query(), 21,
                first.user(), first.candidateChunks(), first.expected()));
        assertThrows(IllegalArgumentException.class,
                () -> loader.validate(new EvalDataset("1.0", invalidTopK), true));

        // DEPT_ISOLATION with authorized=true
        List<EvalDatasetCase> wrongExpected = new ArrayList<>(base);
        wrongExpected.set(0, new EvalDatasetCase(
                first.id(), first.category(), first.query(), first.topK(),
                first.user(), first.candidateChunks(),
                new EvalExpectedOutcome(true, null, null, null, 0)));
        assertThrows(IllegalArgumentException.class,
                () -> loader.validate(new EvalDataset("1.0", wrongExpected), true));
    }
}
