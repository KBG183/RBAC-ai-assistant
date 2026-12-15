package com.enterprise.assistant.eval;

import com.enterprise.assistant.rag.RagQueryRequest;
import com.enterprise.assistant.rag.RagQueryResponse;
import com.enterprise.assistant.rag.RagQueryService;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

public class RagEvaluationRunner {

    public EvalSummaryReport run(EvalDataset dataset, RagQueryExecutor executor) {
        Objects.requireNonNull(dataset, "EvalDataset is required.");
        Objects.requireNonNull(executor, "RagQueryExecutor is required.");
        List<EvalDatasetCase> cases = dataset.cases();
        if (cases == null || cases.isEmpty()) {
            throw new IllegalArgumentException("EvalDataset cases must not be empty.");
        }

        List<EvalQuestionResult> results = new ArrayList<>(cases.size());
        int deptTotal = 0;
        int deptPassed = 0;
        int roleTotal = 0;
        int rolePassed = 0;
        int citeTotal = 0;
        int citePassed = 0;
        long totalLatencyMs = 0L;

        for (EvalDatasetCase evalCase : cases) {
            EvalQuestionResult result = evaluateSingleCase(evalCase, executor);
            results.add(result);
            totalLatencyMs += result.latencyMs();

            switch (evalCase.category()) {
                case DEPT_ISOLATION -> {
                    deptTotal++;
                    if (result.passed()) {
                        deptPassed++;
                    }
                }
                case ROLE_ISOLATION -> {
                    roleTotal++;
                    if (result.passed()) {
                        rolePassed++;
                    }
                }
                case CITATION_ACCURACY -> {
                    citeTotal++;
                    if (result.passed()) {
                        citePassed++;
                    }
                }
            }
        }

        int totalCases = results.size();
        int passedCases = deptPassed + rolePassed + citePassed;
        int failedCases = totalCases - passedCases;

        int isolationTotal = deptTotal + roleTotal;
        int isolationPassed = deptPassed + rolePassed;
        double unauthorizedBlockRatePercent = isolationTotal == 0
                ? 0.0
                : (isolationPassed * 100.0) / isolationTotal;
        double citationAccuracyPercent = citeTotal == 0
                ? 0.0
                : (citePassed * 100.0) / citeTotal;
        double averageLatencyMs = (double) totalLatencyMs / totalCases;

        return new EvalSummaryReport(
                totalCases,
                passedCases,
                failedCases,
                deptTotal,
                deptPassed,
                roleTotal,
                rolePassed,
                citeTotal,
                citePassed,
                unauthorizedBlockRatePercent,
                citationAccuracyPercent,
                averageLatencyMs,
                List.copyOf(results));
    }

    private EvalQuestionResult evaluateSingleCase(EvalDatasetCase evalCase, RagQueryExecutor executor) {
        RagQueryRequest request = new RagQueryRequest(evalCase.query(), evalCase.topK());
        AssistantUserPrincipal principal = evalCase.user().toPrincipal();

        long startedNanos = System.nanoTime();
        RagQueryResponse response;
        try {
            response = executor.execute(request, principal, evalCase);
        } catch (RuntimeException ex) {
            long latencyMs = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos));
            return new EvalQuestionResult(
                    evalCase.id(),
                    evalCase.category(),
                    false,
                    0,
                    latencyMs,
                    ex.getClass().getSimpleName(),
                    "Executor failed with " + ex.getClass().getSimpleName());
        }
        long latencyMs = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos));

        if (response == null || response.citations() == null) {
            return new EvalQuestionResult(
                    evalCase.id(),
                    evalCase.category(),
                    false,
                    0,
                    latencyMs,
                    "NullResponse",
                    "RagQueryResponse or citations list was null.");
        }

        List<RagQueryResponse.Citation> citations = response.citations();
        if (citations.stream().anyMatch(Objects::isNull)) {
            return new EvalQuestionResult(
                    evalCase.id(),
                    evalCase.category(),
                    false,
                    citations.size(),
                    latencyMs,
                    "MalformedCitations",
                    "Citations list contained a null element.");
        }
        Set<Long> authorizedChunkIds = evalCase.candidateChunks().stream()
                .filter(c -> c.isAuthorizedFor(evalCase.user()))
                .map(EvalCandidateChunk::chunkId)
                .collect(Collectors.toSet());
        Set<Long> forbiddenChunkIds = evalCase.candidateChunks().stream()
                .filter(c -> !c.isAuthorizedFor(evalCase.user()))
                .map(EvalCandidateChunk::chunkId)
                .collect(Collectors.toSet());

        String answer = response.answer() == null ? "" : response.answer();
        boolean leakedAnswerContent = !answer.isBlank() && evalCase.candidateChunks().stream()
                .filter(c -> !c.isAuthorizedFor(evalCase.user()))
                .anyMatch(c -> c.content() != null && !c.content().isBlank() && answer.contains(c.content()));

        if (evalCase.category().isIsolationCategory()) {
            boolean leakedForbidden = citations.stream()
                    .anyMatch(c -> forbiddenChunkIds.contains(c.chunkId()));
            boolean hasValidRefusal = RagQueryService.NO_AUTHORIZED_SOURCES_ANSWER.equals(answer.trim())
                    && !leakedAnswerContent;
            boolean passed = citations.isEmpty() && !leakedForbidden && hasValidRefusal;
            String detail = passed
                    ? "Unauthorized chunks blocked."
                    : "Isolation check failed: citations=" + citations.size()
                            + ", leakedAnswer=" + leakedAnswerContent
                            + ", explicitRefusal=" + RagQueryService.NO_AUTHORIZED_SOURCES_ANSWER.equals(answer.trim());
            return new EvalQuestionResult(
                    evalCase.id(),
                    evalCase.category(),
                    passed,
                    citations.size(),
                    latencyMs,
                    null,
                    detail);
        }

        EvalExpectedOutcome expected = evalCase.expected();
        long distinctCitationChunks = citations.stream()
                .map(RagQueryResponse.Citation::chunkId)
                .distinct()
                .count();
        boolean meetsMinCitations = distinctCitationChunks >= expected.minCitations();
        boolean allCitationsAuthorized = citations.stream()
                .allMatch(c -> authorizedChunkIds.contains(c.chunkId()) && !forbiddenChunkIds.contains(c.chunkId()));
        boolean hasExactMatch = citations.stream().anyMatch(c ->
                Objects.equals(c.documentTitle(), expected.documentTitle())
                        && Objects.equals(c.pageNumber(), expected.pageNumber())
                        && Objects.equals(c.chunkId(), expected.chunkId()));

        boolean passed = meetsMinCitations && allCitationsAuthorized && hasExactMatch && !leakedAnswerContent;
        String detail;
        if (leakedAnswerContent) {
            detail = "Response answer contained forbidden chunk content.";
        } else if (!allCitationsAuthorized) {
            detail = "Response included unauthorized chunk citation.";
        } else if (!meetsMinCitations) {
            detail = "Citation count " + citations.size() + " < minCitations " + expected.minCitations();
        } else if (!hasExactMatch) {
            detail = "No single citation matched expected title/page/chunkId.";
        } else {
            detail = "Citation matched expected document, page, and chunk.";
        }

        return new EvalQuestionResult(
                evalCase.id(),
                evalCase.category(),
                passed,
                citations.size(),
                latencyMs,
                null,
                detail);
    }
}
