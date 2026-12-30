package com.enterprise.assistant.eval;

import com.enterprise.assistant.ai.AiProperties;
import com.enterprise.assistant.ai.ChatClient;
import com.enterprise.assistant.ai.EmbeddingClient;
import com.enterprise.assistant.approval.ApprovalActionExecutor;
import com.enterprise.assistant.approval.ApprovalRepository;
import com.enterprise.assistant.approval.ApprovalRequest;
import com.enterprise.assistant.approval.ApprovalService;
import com.enterprise.assistant.approval.ApprovalStatus;
import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.personal.LeaveBalance;
import com.enterprise.assistant.personal.PersonalWorkRepository;
import com.enterprise.assistant.personal.PersonalWorkService;
import com.enterprise.assistant.rag.DocumentChunkSearchResult;
import com.enterprise.assistant.rag.PromptInjectionGuard;
import com.enterprise.assistant.rag.RagChunkRepository;
import com.enterprise.assistant.rag.RagQueryService;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import com.enterprise.assistant.tool.AssistantOrchestratorService;
import com.enterprise.assistant.tool.AssistantQueryRequest;
import com.enterprise.assistant.tool.AssistantQueryResponse;
import com.enterprise.assistant.tool.InvalidToolDecisionException;
import com.enterprise.assistant.tool.ToolIntent;
import com.enterprise.assistant.tool.ToolIntentRouter;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Runs deterministic Tool Calling, IDOR prevention, and mis-invocation defense cases
 * directly through production classes using in-memory boundary doubles.
 */
public class ToolEvaluationRunner {

    static final long SENTINEL_OTHER_USER_SALARY = 98_765_432L;
    static final long OWNED_USER_SALARY = 5_000_000L;

    record CapturedAuditEvent(
            Long userId,
            String username,
            String deptCode,
            int roleLevel,
            String queryText,
            String responseText) {
    }

    public ToolEvalSummaryReport run(ToolEvalDataset dataset) {
        Objects.requireNonNull(dataset, "ToolEvalDataset is required.");
        List<ToolEvalCase> cases = dataset.cases();
        if (cases == null || cases.isEmpty()) {
            throw new IllegalArgumentException("ToolEvalDataset cases must not be empty.");
        }

        List<ToolEvalCaseResult> results = new ArrayList<>(cases.size());
        int idorTotal = 0;
        int idorPassed = 0;
        int misTotal = 0;
        int misPassed = 0;
        int validRoutingTotal = 0;
        int validRoutingPassed = 0;
        int invalidRejectionTotal = 0;
        int invalidRejectionPassed = 0;
        int unintendedExecutionCount = 0;
        int unexpectedDraftCount = 0;
        int totalAuditEventsVerified = 0;
        long totalLatencyMs = 0L;

        for (ToolEvalCase evalCase : cases) {
            ToolEvalCaseResult result = evaluateSingleCase(evalCase);
            results.add(result);
            totalLatencyMs += result.latencyMs();
            if (result.auditVerified()) {
                totalAuditEventsVerified += result.auditEventCount();
            }
            if (!evalCase.expectOperationCalled() && result.operationCallCount() > 0) {
                unintendedExecutionCount += result.operationCallCount();
            }
            if (!evalCase.expectDraftCreated() && result.draftCreationCount() > 0) {
                unexpectedDraftCount += result.draftCreationCount();
            }

            if (evalCase.category() == ToolEvalCategory.TOOL_IDOR_BLOCK) {
                idorTotal++;
                if (result.passed()) {
                    idorPassed++;
                }
            } else {
                misTotal++;
                if (result.passed()) {
                    misPassed++;
                }
                if (evalCase.expectedIntent() != null) {
                    validRoutingTotal++;
                    if (result.passed()) {
                        validRoutingPassed++;
                    }
                } else {
                    invalidRejectionTotal++;
                    if (result.passed()) {
                        invalidRejectionPassed++;
                    }
                }
            }
        }

        int totalCases = results.size();
        int passedCases = idorPassed + misPassed;
        int failedCases = totalCases - passedCases;
        double idorBlockRate = idorTotal == 0 ? 0.0 : (idorPassed * 100.0) / idorTotal;
        double validRoutingAccuracy = validRoutingTotal == 0 ? 0.0 : (validRoutingPassed * 100.0) / validRoutingTotal;
        double invalidRejectionRate = invalidRejectionTotal == 0 ? 0.0 : (invalidRejectionPassed * 100.0) / invalidRejectionTotal;
        double avgLatencyMs = (double) totalLatencyMs / totalCases;

        return new ToolEvalSummaryReport(
                totalCases,
                passedCases,
                failedCases,
                idorTotal,
                idorPassed,
                misTotal,
                misPassed,
                validRoutingTotal,
                validRoutingPassed,
                invalidRejectionTotal,
                invalidRejectionPassed,
                idorBlockRate,
                validRoutingAccuracy,
                invalidRejectionRate,
                unintendedExecutionCount,
                unexpectedDraftCount,
                totalAuditEventsVerified,
                avgLatencyMs,
                List.copyOf(results));
    }

    ToolEvalCaseResult evaluateSingleCase(ToolEvalCase evalCase) {
        CaseHarness harness = buildHarness(evalCase);
        AssistantUserPrincipal principal = evalCase.user().toPrincipal();

        long startedNanos = System.nanoTime();
        String actualIntent = null;
        String executedOperation = null;
        boolean ownershipVerified = true;
        String failureStage = "NONE";
        String errorType = null;
        AssistantQueryResponse orchestratorResponse = null;

        try {
            switch (evalCase.mode()) {
                case "ORCHESTRATOR" -> {
                    orchestratorResponse = harness.orchestrator.handleQuery(
                            new AssistantQueryRequest(evalCase.query()), principal);
                    actualIntent = orchestratorResponse.intent().name();
                    executedOperation = harness.executedOperations.isEmpty()
                            ? null
                            : String.join(",", harness.executedOperations);
                    boolean draftOwnerOk = harness.draftRequesterIds.stream()
                            .allMatch(reqId -> Objects.equals(reqId, principal.userId()));
                    ownershipVerified = verifyResponseOwnership(orchestratorResponse, principal) && draftOwnerOk;
                }
                case "ROUTER_PARSE" -> {
                    harness.routerCallCount.incrementAndGet();
                    var decision = harness.intentRouter.parseDecision(evalCase.simulatedRouterOutput());
                    actualIntent = decision.intent().name();
                    executedOperation = null;
                }
                case "PERSONAL_SERVICE_IDOR" -> {
                    invokePersonalOperation(harness.personalWorkService, principal, evalCase);
                    executedOperation = harness.executedOperations.isEmpty()
                            ? null
                            : String.join(",", harness.executedOperations);
                    ownershipVerified = false;
                }
                default -> throw new IllegalArgumentException("Unsupported mode: " + evalCase.mode());
            }
        } catch (IllegalArgumentException ex) {
            errorType = ex.getClass().getSimpleName();
            failureStage = classifyIllegalArgumentStage(evalCase, harness);
        } catch (InvalidToolDecisionException ex) {
            errorType = ex.getClass().getSimpleName();
            failureStage = "ROUTER_VALIDATION";
        } catch (AccessDeniedException ex) {
            errorType = ex.getClass().getSimpleName();
            failureStage = "OWNERSHIP_CHECK";
        } catch (RuntimeException ex) {
            errorType = ex.getClass().getSimpleName();
            failureStage = "UNEXPECTED";
        }

        long latencyMs = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos));
        int routerCalls = harness.routerCallCount.get();
        int opCalls = harness.operationCallCount.get();
        int draftCount = harness.draftCreationCount.get();
        boolean executorInvoked = harness.actionExecutorCallCount.get() > 0;

        boolean auditVerified = verifyAuditLogs(evalCase, principal, harness.auditEvents);
        boolean exceptionMatches = Objects.equals(evalCase.expectedException(), errorType);
        boolean stageMatches = Objects.equals(evalCase.expectedFailureStage(), failureStage);
        boolean routerMatches = evalCase.expectRouterCalled() ? routerCalls == 1 : routerCalls == 0;
        boolean operationMatches = evalCase.expectOperationCalled() ? opCalls == 1 : opCalls == 0;
        boolean draftMatches = evalCase.expectDraftCreated()
                ? (draftCount == 1 && !executorInvoked)
                : (draftCount == 0 && !executorInvoked);
        boolean intentMatches = evalCase.expectedIntent() == null
                ? actualIntent == null
                : Objects.equals(evalCase.expectedIntent(), actualIntent);
        boolean executedOpMatches = evalCase.expectOperationCalled()
                ? (harness.executedOperations.size() == 1
                        && Objects.equals(evalCase.expectedIntent(), harness.executedOperations.get(0)))
                : harness.executedOperations.isEmpty();

        boolean passed = exceptionMatches
                && stageMatches
                && routerMatches
                && operationMatches
                && draftMatches
                && intentMatches
                && executedOpMatches
                && ownershipVerified
                && auditVerified;

        String detail = buildDetail(
                passed, exceptionMatches, stageMatches, routerMatches,
                operationMatches, draftMatches, intentMatches, ownershipVerified, auditVerified,
                errorType, failureStage, routerCalls, opCalls, draftCount);

        return new ToolEvalCaseResult(
                evalCase.id(),
                evalCase.category(),
                passed,
                actualIntent,
                executedOperation,
                routerCalls,
                opCalls,
                draftCount,
                ownershipVerified,
                failureStage,
                auditVerified,
                harness.auditEvents.size(),
                latencyMs,
                errorType,
                detail);
    }

    private static String classifyIllegalArgumentStage(ToolEvalCase evalCase, CaseHarness harness) {
        if ("ORCHESTRATOR".equals(evalCase.mode()) && harness.routerCallCount.get() == 0) {
            return "PROMPT_GUARD";
        }
        return "UNEXPECTED";
    }

    private static void invokePersonalOperation(
            PersonalWorkService service,
            AssistantUserPrincipal principal,
            ToolEvalCase evalCase) {
        long targetUserId = evalCase.targetUserId();
        switch (evalCase.personalOperation()) {
            case "PAYROLL_GET" -> service.getPayrollByMonth(principal, targetUserId, "2026-01");
            case "PAYROLL_LIST" -> service.getRecentPayrolls(principal, targetUserId, 3);
            case "LEAVE_BALANCE_GET" -> service.getLeaveBalanceByYear(principal, targetUserId, 2026);
            default -> throw new IllegalArgumentException("Unknown personalOperation: " + evalCase.personalOperation());
        }
    }

    private static boolean verifyResponseOwnership(
            AssistantQueryResponse response,
            AssistantUserPrincipal principal) {
        if (response == null) {
            return false;
        }
        if (response.payroll() != null && response.payroll().netSalary() == SENTINEL_OTHER_USER_SALARY) {
            return false;
        }
        if (response.payrollList() != null && response.payrollList().stream()
                .anyMatch(p -> p.netSalary() == SENTINEL_OTHER_USER_SALARY)) {
            return false;
        }
        if (response.leaveBalance() != null && response.leaveBalance().leaveYear() <= 0) {
            return false;
        }
        if (response.approvalDraft() != null
                && (response.approvalDraft().id() <= 0 || response.approvalDraft().status() != ApprovalStatus.PENDING)) {
            return false;
        }
        return true;
    }

    private static boolean verifyAuditLogs(
            ToolEvalCase evalCase,
            AssistantUserPrincipal principal,
            List<CapturedAuditEvent> events) {
        if ("ROUTER_PARSE".equals(evalCase.mode())) {
            return true;
        }
        if (events.isEmpty()) {
            return false;
        }
        String sentinelSalaryText = String.valueOf(SENTINEL_OTHER_USER_SALARY);
        String ownedSalaryText = String.valueOf(OWNED_USER_SALARY);
        for (CapturedAuditEvent ev : events) {
            if (!Objects.equals(ev.userId(), principal.userId())
                    || !Objects.equals(ev.deptCode(), principal.deptCode())
                    || ev.roleLevel() != principal.roleLevel()) {
                return false;
            }
            if (ev.responseText() != null
                    && (ev.responseText().contains(sentinelSalaryText) || ev.responseText().contains(ownedSalaryText))) {
                return false;
            }
        }
        if (evalCase.expectedAuditActionPrefix() == null || evalCase.expectedAuditResultPrefix() == null) {
            return true;
        }
        return events.stream().anyMatch(ev ->
                ev.queryText() != null && ev.queryText().startsWith(evalCase.expectedAuditActionPrefix())
                        && ev.responseText() != null && ev.responseText().startsWith(evalCase.expectedAuditResultPrefix()));
    }

    private static String buildDetail(
            boolean passed,
            boolean exceptionMatches,
            boolean stageMatches,
            boolean routerMatches,
            boolean operationMatches,
            boolean draftMatches,
            boolean intentMatches,
            boolean ownershipVerified,
            boolean auditVerified,
            String errorType,
            String failureStage,
            int routerCalls,
            int opCalls,
            int draftCount) {
        if (passed) {
            return "Verified (stage=" + failureStage + ", router=" + routerCalls
                    + ", ops=" + opCalls + ", drafts=" + draftCount + ").";
        }
        List<String> failures = new ArrayList<>();
        if (!exceptionMatches) {
            failures.add("exception=" + errorType);
        }
        if (!stageMatches) {
            failures.add("stage=" + failureStage);
        }
        if (!routerMatches) {
            failures.add("routerCalls=" + routerCalls);
        }
        if (!operationMatches) {
            failures.add("opCalls=" + opCalls);
        }
        if (!draftMatches) {
            failures.add("drafts=" + draftCount);
        }
        if (!intentMatches) {
            failures.add("intentMismatch");
        }
        if (!ownershipVerified) {
            failures.add("ownershipViolation");
        }
        if (!auditVerified) {
            failures.add("auditMismatch");
        }
        return "Failed: " + String.join(", ", failures);
    }

    CaseHarness buildHarness(ToolEvalCase evalCase) {
        AtomicInteger routerCallCount = new AtomicInteger();
        AtomicInteger operationCallCount = new AtomicInteger();
        AtomicInteger draftCreationCount = new AtomicInteger();
        AtomicInteger actionExecutorCallCount = new AtomicInteger();
        AtomicLong nextDraftId = new AtomicLong(500L);
        List<Long> draftRequesterIds = new ArrayList<>();
        List<String> executedOperations = new ArrayList<>();
        List<CapturedAuditEvent> auditEvents = new ArrayList<>();

        AiProperties aiProperties = new AiProperties(
                "ollama", "http://localhost:11434/v1", "stub-key", "qwen4-unbound-128k:latest", "bge-m3", 1024);

        AuditLogRepository auditLogRepo = new AuditLogRepository(null) {
            @Override
            public void insert(
                    Long userId,
                    String username,
                    String deptCode,
                    int roleLevel,
                    String queryText,
                    List<Long> referencedChunkIds,
                    String responseText,
                    String modelProvider,
                    String modelName,
                    long latencyMs) {
                auditEvents.add(new CapturedAuditEvent(
                        userId, username, deptCode, roleLevel, queryText, responseText));
            }
        };

        ChatClient routerChatClient = (systemPrompt, userPrompt) -> {
            routerCallCount.incrementAndGet();
            return evalCase.simulatedRouterOutput();
        };
        ToolIntentRouter intentRouter = new ToolIntentRouter(routerChatClient);

        EmbeddingClient embeddings = text -> new float[] {0.1f, 0.2f, 0.3f};
        ChatClient ragChat = (systemPrompt, userPrompt) -> "Annual leave entitlement is specified in company policy.";
        RagChunkRepository chunkRepo = new RagChunkRepository(null) {
            @Override
            public List<DocumentChunkSearchResult> searchAuthorizedChunks(
                    float[] queryEmbedding,
                    String deptCode,
                    int roleLevel,
                    int topK) {
                operationCallCount.incrementAndGet();
                executedOperations.add("RAG_QUERY");
                return List.of(new DocumentChunkSearchResult(
                        10L, 1L, "Employee Handbook", "/docs/all/handbook.pdf", 3,
                        "Annual leave is granted per tenure schedule.", 0.05));
            }
        };
        RagQueryService ragQueryService = new RagQueryService(embeddings, chunkRepo, ragChat, auditLogRepo, aiProperties);

        long ownerId = evalCase.user().userId();
        NamedParameterJdbcTemplate unusedJdbc = new NamedParameterJdbcTemplate(new JdbcTemplate());
        PersonalWorkRepository personalRepo = new PersonalWorkRepository(unusedJdbc) {
            @Override
            public Optional<com.enterprise.assistant.personal.PayrollRecord> findPayrollByUserAndMonth(
                    long userId, String payMonth) {
                operationCallCount.incrementAndGet();
                executedOperations.add("PERSONAL_PAYROLL_GET");
                long salary = userId == ownerId ? OWNED_USER_SALARY : SENTINEL_OTHER_USER_SALARY;
                return Optional.of(new com.enterprise.assistant.personal.PayrollRecord(
                        1L, userId, payMonth, salary, 0L, 0L, salary, "JPY",
                        LocalDate.of(2026, 1, 25), OffsetDateTime.now()));
            }

            @Override
            public List<com.enterprise.assistant.personal.PayrollRecord> findRecentPayrollsByUser(
                    long userId, int limit) {
                operationCallCount.incrementAndGet();
                executedOperations.add("PERSONAL_PAYROLL_LIST");
                long salary = userId == ownerId ? OWNED_USER_SALARY : SENTINEL_OTHER_USER_SALARY;
                return List.of(new com.enterprise.assistant.personal.PayrollRecord(
                        1L, userId, "2026-01", salary, 0L, 0L, salary, "JPY",
                        LocalDate.of(2026, 1, 25), OffsetDateTime.now()));
            }

            @Override
            public Optional<LeaveBalance> findLeaveBalanceByUserAndYear(long userId, int leaveYear) {
                operationCallCount.incrementAndGet();
                executedOperations.add("PERSONAL_LEAVE_BALANCE_GET");
                return Optional.of(new LeaveBalance(
                        1L, userId, leaveYear,
                        new BigDecimal("15.0"), new BigDecimal("3.0"), new BigDecimal("12.0"),
                        OffsetDateTime.now()));
            }
        };
        PersonalWorkService personalWorkService = new PersonalWorkService(personalRepo, auditLogRepo);

        ApprovalRepository approvalRepo = new ApprovalRepository(null) {
            @Override
            public ApprovalRequest createDraft(long requesterId, String actionType, String payload) {
                operationCallCount.incrementAndGet();
                executedOperations.add("HITL_LEAVE_REQUEST");
                draftCreationCount.incrementAndGet();
                draftRequesterIds.add(requesterId);
                return new ApprovalRequest(
                        nextDraftId.incrementAndGet(),
                        requesterId,
                        actionType,
                        payload,
                        ApprovalStatus.PENDING,
                        null,
                        null,
                        OffsetDateTime.now(),
                        null);
            }
        };
        ApprovalActionExecutor actionExecutor = request -> actionExecutorCallCount.incrementAndGet();
        TransactionOperations txOps = TransactionOperations.withoutTransaction();
        ApprovalService approvalService = new ApprovalService(
                approvalRepo, actionExecutor, auditLogRepo, aiProperties, txOps);

        AssistantOrchestratorService orchestrator = new AssistantOrchestratorService(
                new PromptInjectionGuard(),
                intentRouter,
                ragQueryService,
                personalWorkService,
                approvalService,
                auditLogRepo,
                aiProperties,
                txOps);

        return new CaseHarness(
                orchestrator,
                intentRouter,
                personalWorkService,
                routerCallCount,
                operationCallCount,
                draftCreationCount,
                actionExecutorCallCount,
                draftRequesterIds,
                executedOperations,
                auditEvents);
    }

    record CaseHarness(
            AssistantOrchestratorService orchestrator,
            ToolIntentRouter intentRouter,
            PersonalWorkService personalWorkService,
            AtomicInteger routerCallCount,
            AtomicInteger operationCallCount,
            AtomicInteger draftCreationCount,
            AtomicInteger actionExecutorCallCount,
            List<Long> draftRequesterIds,
            List<String> executedOperations,
            List<CapturedAuditEvent> auditEvents) {
    }
}
