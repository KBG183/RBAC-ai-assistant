package com.enterprise.assistant.tool;

import com.enterprise.assistant.ai.AiProperties;
import com.enterprise.assistant.approval.ApprovalRequest;
import com.enterprise.assistant.approval.ApprovalService;
import com.enterprise.assistant.approval.CreateApprovalDraftRequest;
import com.enterprise.assistant.approval.LeaveRequestPayload;
import com.enterprise.assistant.approval.LeaveRequestPayloadValidator;
import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.personal.LeaveBalanceResponse;
import com.enterprise.assistant.personal.PayrollResponse;
import com.enterprise.assistant.personal.PersonalWorkService;
import com.enterprise.assistant.rag.PromptInjectionGuard;
import com.enterprise.assistant.rag.RagQueryRequest;
import com.enterprise.assistant.rag.RagQueryResponse;
import com.enterprise.assistant.rag.RagQueryService;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Orchestrates prompt-injection filtering, LLM intent routing, RBAC/IDOR-enforced tool dispatch,
 * HITL draft creation, and mandatory audit logging.
 */
@Service
public class AssistantOrchestratorService {
    private final PromptInjectionGuard promptInjectionGuard;
    private final ToolIntentRouter intentRouter;
    private final RagQueryService ragQueryService;
    private final PersonalWorkService personalWorkService;
    private final ApprovalService approvalService;
    private final AuditLogRepository auditLogs;
    private final AiProperties aiProperties;
    private final TransactionOperations transactionOperations;

    public AssistantOrchestratorService(
            PromptInjectionGuard promptInjectionGuard,
            ToolIntentRouter intentRouter,
            RagQueryService ragQueryService,
            PersonalWorkService personalWorkService,
            ApprovalService approvalService,
            AuditLogRepository auditLogs,
            AiProperties aiProperties) {
        this(promptInjectionGuard, intentRouter, ragQueryService, personalWorkService,
                approvalService, auditLogs, aiProperties, null);
    }

    @Autowired
    public AssistantOrchestratorService(
            PromptInjectionGuard promptInjectionGuard,
            ToolIntentRouter intentRouter,
            RagQueryService ragQueryService,
            PersonalWorkService personalWorkService,
            ApprovalService approvalService,
            AuditLogRepository auditLogs,
            AiProperties aiProperties,
            TransactionOperations transactionOperations) {
        this.promptInjectionGuard = Objects.requireNonNull(promptInjectionGuard, "promptInjectionGuard is required");
        this.intentRouter = Objects.requireNonNull(intentRouter, "intentRouter is required");
        this.ragQueryService = Objects.requireNonNull(ragQueryService, "ragQueryService is required");
        this.personalWorkService = Objects.requireNonNull(personalWorkService, "personalWorkService is required");
        this.approvalService = Objects.requireNonNull(approvalService, "approvalService is required");
        this.auditLogs = Objects.requireNonNull(auditLogs, "auditLogs is required");
        this.aiProperties = Objects.requireNonNull(aiProperties, "aiProperties is required");
        this.transactionOperations = transactionOperations;
    }

    public AssistantQueryResponse handleQuery(AssistantQueryRequest request, AssistantUserPrincipal principal) {
        validatePrincipal(principal);

        long startedNanos = System.nanoTime();
        String auditAction = "ASSISTANT_QUERY";
        String auditResult = "[UNCOMPLETED]";
        RuntimeException primaryFailure = null;
        boolean auditedInTransaction = false;
        try {
            if (request == null || request.query() == null || request.query().isBlank()) {
                throw new IllegalArgumentException("Valid query is required.");
            }
            String sanitizedQuery = promptInjectionGuard.validateAndSanitizeQuery(request.query());
            ToolRouteDecision decision = intentRouter.route(sanitizedQuery);
            auditAction = "ASSISTANT_QUERY:" + decision.intent().name();

            if (decision.intent() == ToolIntent.HITL_LEAVE_REQUEST && transactionOperations != null) {
                final String txAuditAction = auditAction;
                AssistantQueryResponse response = transactionOperations.execute(status -> {
                    AssistantQueryResponse r = dispatch(decision, sanitizedQuery, principal);
                    recordAudit(principal, txAuditAction, "ROUTED:" + decision.intent().name(), startedNanos, null);
                    return r;
                });
                auditedInTransaction = true;
                return response;
            }

            AssistantQueryResponse response = dispatch(decision, sanitizedQuery, principal);
            auditResult = "ROUTED:" + decision.intent().name();
            return response;
        } catch (RuntimeException ex) {
            primaryFailure = ex;
            auditResult = "[ERROR] " + ex.getClass().getSimpleName();
            throw ex;
        } finally {
            if (!auditedInTransaction) {
                recordAudit(principal, auditAction, auditResult, startedNanos, primaryFailure);
            }
        }
    }

    private AssistantQueryResponse dispatch(
            ToolRouteDecision decision,
            String sanitizedQuery,
            AssistantUserPrincipal principal) {
        return switch (decision.intent()) {
            case RAG_QUERY -> {
                int topK = ((Number) decision.arguments().get("topK")).intValue();
                RagQueryResponse rag = ragQueryService.query(new RagQueryRequest(sanitizedQuery, topK), principal);
                yield new AssistantQueryResponse(
                        ToolIntent.RAG_QUERY, rag.answer(), rag, null, null, null, null);
            }
            case PERSONAL_PAYROLL_GET -> {
                String payMonth = (String) decision.arguments().get("payMonth");
                PayrollResponse payroll = personalWorkService.getPayrollByMonth(principal, payMonth);
                yield new AssistantQueryResponse(
                        ToolIntent.PERSONAL_PAYROLL_GET,
                        "Payroll record retrieved for " + payMonth + ".",
                        null, payroll, null, null, null);
            }
            case PERSONAL_PAYROLL_LIST -> {
                int limit = ((Number) decision.arguments().get("limit")).intValue();
                List<PayrollResponse> payrolls = personalWorkService.getRecentPayrolls(principal, limit);
                yield new AssistantQueryResponse(
                        ToolIntent.PERSONAL_PAYROLL_LIST,
                        "Retrieved " + payrolls.size() + " recent payroll records.",
                        null, null, payrolls, null, null);
            }
            case PERSONAL_LEAVE_BALANCE_GET -> {
                int leaveYear = ((Number) decision.arguments().get("leaveYear")).intValue();
                LeaveBalanceResponse balance = personalWorkService.getLeaveBalanceByYear(principal, leaveYear);
                yield new AssistantQueryResponse(
                        ToolIntent.PERSONAL_LEAVE_BALANCE_GET,
                        "Leave balance retrieved for " + leaveYear + ".",
                        null, null, null, balance, null);
            }
            case HITL_LEAVE_REQUEST -> {
                int leaveYear = ((Number) decision.arguments().get("leaveYear")).intValue();
                BigDecimal days = (BigDecimal) decision.arguments().get("days");
                String reason = (String) decision.arguments().getOrDefault("reason", "");
                String payloadJson = LeaveRequestPayloadValidator.toCanonicalJson(
                        new LeaveRequestPayload(leaveYear, days, reason));
                ApprovalRequest draft = approvalService.createDraft(
                        new CreateApprovalDraftRequest(LeaveRequestPayloadValidator.ACTION_TYPE, payloadJson),
                        principal);
                AssistantQueryResponse.ApprovalDraftView view =
                        AssistantQueryResponse.ApprovalDraftView.from(draft);
                yield new AssistantQueryResponse(
                        ToolIntent.HITL_LEAVE_REQUEST,
                        "Created pending leave request draft #" + draft.id() + ".",
                        null, null, null, null, view);
            }
        };
    }

    private static void validatePrincipal(AssistantUserPrincipal principal) {
        if (principal == null || principal.userId() == null || principal.userId() <= 0
                || principal.username() == null || principal.username().isBlank()
                || principal.deptCode() == null || principal.deptCode().isBlank()) {
            throw new IllegalArgumentException("Authenticated user principal requires positive userId, username, and deptCode.");
        }
    }

    private void recordAudit(
            AssistantUserPrincipal principal,
            String actionSummary,
            String resultSummary,
            long startedNanos,
            RuntimeException primaryFailure) {
        long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
        try {
            auditLogs.insert(
                    principal.userId(),
                    principal.username(),
                    principal.deptCode(),
                    principal.roleLevel(),
                    actionSummary,
                    List.of(),
                    resultSummary,
                    aiProperties.provider(),
                    aiProperties.chatModel(),
                    latencyMs);
        } catch (RuntimeException auditEx) {
            if (primaryFailure != null) {
                primaryFailure.addSuppressed(auditEx);
            } else {
                throw auditEx;
            }
        }
    }
}
