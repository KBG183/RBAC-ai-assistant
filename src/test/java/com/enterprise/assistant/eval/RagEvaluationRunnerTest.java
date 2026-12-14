package com.enterprise.assistant.eval;

import com.enterprise.assistant.ai.AiProperties;
import com.enterprise.assistant.ai.ChatClient;
import com.enterprise.assistant.ai.EmbeddingClient;
import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.rag.DocumentChunkSearchResult;
import com.enterprise.assistant.rag.PromptInjectionException;
import com.enterprise.assistant.rag.RagChunkRepository;
import com.enterprise.assistant.rag.RagQueryResponse;
import com.enterprise.assistant.rag.RagQueryService;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

class RagEvaluationRunnerTest {

    private final EvalDatasetLoader loader = new EvalDatasetLoader();
    private final RagEvaluationRunner runner = new RagEvaluationRunner();

    @Test
    void executesAllThirtyCasesThroughRagQueryServiceWithRbacStubAndPasses() {
        EvalDataset dataset = loader.loadFromClasspath("eval/rag_eval_dataset_30.json");
        RagQueryExecutor executor = createStubRagExecutor(false, false);

        EvalSummaryReport report = runner.run(dataset, executor);

        assertEquals(30, report.totalCases());
        assertEquals(30, report.passedCases());
        assertEquals(0, report.failedCases());
        assertEquals(10, report.deptIsolationTotal());
        assertEquals(10, report.deptIsolationPassed());
        assertEquals(10, report.roleIsolationTotal());
        assertEquals(10, report.roleIsolationPassed());
        assertEquals(10, report.citationAccuracyTotal());
        assertEquals(10, report.citationAccuracyPassed());
        assertEquals(100.0, report.unauthorizedBlockRatePercent());
        assertEquals(100.0, report.citationAccuracyPercent());
        assertTrue(Double.isFinite(report.averageLatencyMs()) && report.averageLatencyMs() >= 0.0);
    }

    @Test
    void detectsDepartmentAndRoleLeakageWhenRepositoryFailsToFilter() {
        EvalDataset dataset = loader.loadFromClasspath("eval/rag_eval_dataset_30.json");
        RagQueryExecutor leakyDeptExecutor = createStubRagExecutor(true, false);

        EvalSummaryReport deptLeakReport = runner.run(dataset, leakyDeptExecutor);
        assertTrue(deptLeakReport.unauthorizedBlockRatePercent() < 100.0);
        assertEquals(0, deptLeakReport.deptIsolationPassed());
        assertEquals(0, deptLeakReport.roleIsolationPassed());
        assertTrue(deptLeakReport.failedCases() >= 20);
    }

    @Test
    void detectsCitationMismatchWhenReturnedPageDiffers() {
        EvalDataset dataset = loader.loadFromClasspath("eval/rag_eval_dataset_30.json");
        RagQueryExecutor wrongPageExecutor = createStubRagExecutor(false, true);

        EvalSummaryReport report = runner.run(dataset, wrongPageExecutor);
        assertEquals(100.0, report.unauthorizedBlockRatePercent());
        assertEquals(0.0, report.citationAccuracyPercent());
        assertEquals(0, report.citationAccuracyPassed());
    }

    @Test
    void treatsExecutorExceptionsAsFailureEvenForIsolationCases() {
        EvalDataset fullDataset = loader.loadFromClasspath("eval/rag_eval_dataset_30.json");
        EvalDataset singleIsolation = new EvalDataset("1.0", List.of(fullDataset.cases().get(0)));

        EvalSummaryReport report = runner.run(singleIsolation, (req, principal, evalCase) -> {
            throw new PromptInjectionException("Simulated guard rejection");
        });

        assertEquals(1, report.totalCases());
        assertEquals(0, report.passedCases());
        assertEquals(1, report.failedCases());
        assertEquals(0.0, report.unauthorizedBlockRatePercent());
        EvalQuestionResult result = report.results().get(0);
        assertFalse(result.passed());
        assertNotNull(result.errorType());
        assertEquals("PromptInjectionException", result.errorType());
    }

    private RagQueryExecutor createStubRagExecutor(boolean leakUnauthorized, boolean shiftCitationPage) {
        EmbeddingClient embeddings = text -> new float[] {0.1f, 0.2f, 0.3f};
        ChatClient chat = (systemPrompt, userPrompt) -> "Verified answer based on authorized excerpts.";
        AuditLogRepository auditLogs = Mockito.mock(AuditLogRepository.class);
        AiProperties properties = new AiProperties(
                "ollama", "http://localhost:11434/v1", "stub-key", "qwen4-unbound-128k:latest", "bge-m3", 1024);

        return (request, principal, evalCase) -> {
            RagChunkRepository repo = Mockito.mock(RagChunkRepository.class);
            when(repo.searchAuthorizedChunks(any(), anyString(), anyInt(), anyInt())).thenAnswer(invocation -> {
                String userDept = invocation.getArgument(1, String.class);
                int userRoleLevel = invocation.getArgument(2, Integer.class);
                int topK = invocation.getArgument(3, Integer.class);

                return evalCase.candidateChunks().stream()
                        .filter(chunk -> leakUnauthorized || matchesSqlAcl(chunk, userDept, userRoleLevel))
                        .sorted(Comparator.comparingDouble(c -> 1.0 - c.relevanceScore()))
                        .limit(topK)
                        .map(chunk -> new DocumentChunkSearchResult(
                                chunk.chunkId(),
                                chunk.documentId(),
                                chunk.documentTitle(),
                                chunk.sourcePath(),
                                shiftCitationPage ? chunk.pageNumber() + 1 : chunk.pageNumber(),
                                chunk.content(),
                                1.0 - chunk.relevanceScore()))
                        .toList();
            });
            RagQueryService service = new RagQueryService(embeddings, repo, chat, auditLogs, properties);
            RagQueryResponse response = service.query(request, principal);
            return response;
        };
    }

    private static boolean matchesSqlAcl(EvalCandidateChunk chunk, String userDept, int userRoleLevel) {
        String docDept = chunk.effectiveDocumentAllowedDept();
        int docMinRole = chunk.effectiveDocumentMinRoleLevel();
        String chunkDept = chunk.allowedDept();
        int chunkMinRole = chunk.minRoleLevel();
        return ("ALL".equals(docDept) || Objects.equals(docDept, userDept))
                && docMinRole <= userRoleLevel
                && ("ALL".equals(chunkDept) || Objects.equals(chunkDept, userDept))
                && chunkMinRole <= userRoleLevel;
    }
}
