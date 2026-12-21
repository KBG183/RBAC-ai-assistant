package com.enterprise.assistant.approval;

import com.enterprise.assistant.ai.AiProperties;
import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.json.JsonParserFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Coordinates Human-in-the-Loop (HITL) draft creation and transactional approval/rejection.
 */
@Service
public class ApprovalService {
    public static final int MIN_APPROVER_ROLE_LEVEL = 20;
    public static final int EXECUTIVE_APPROVER_ROLE_LEVEL = 30;
    private static final Logger log = LoggerFactory.getLogger(ApprovalService.class);

    private final ApprovalRepository approvalRepository;
    private final ApprovalActionExecutor actionExecutor;
    private final AuditLogRepository auditLogs;
    private final AiProperties aiProperties;
    private final TransactionOperations transactionOperations;
    private final ApprovalFailureAuditService failureAuditService;

    public ApprovalService(
            ApprovalRepository approvalRepository,
            ApprovalActionExecutor actionExecutor,
            AuditLogRepository auditLogs,
            AiProperties aiProperties,
            TransactionOperations transactionOperations) {
        this(approvalRepository, actionExecutor, auditLogs, aiProperties, transactionOperations, null);
    }

    @Autowired
    public ApprovalService(
            ApprovalRepository approvalRepository,
            ApprovalActionExecutor actionExecutor,
            AuditLogRepository auditLogs,
            AiProperties aiProperties,
            TransactionOperations transactionOperations,
            ApprovalFailureAuditService failureAuditService) {
        this.approvalRepository = Objects.requireNonNull(approvalRepository, "approvalRepository is required");
        this.actionExecutor = Objects.requireNonNull(actionExecutor, "actionExecutor is required");
        this.auditLogs = Objects.requireNonNull(auditLogs, "auditLogs is required");
        this.aiProperties = Objects.requireNonNull(aiProperties, "aiProperties is required");
        this.transactionOperations = Objects.requireNonNull(transactionOperations, "transactionOperations is required");
        this.failureAuditService = failureAuditService;
    }

    public ApprovalRequest createDraft(CreateApprovalDraftRequest request, AssistantUserPrincipal requester) {
        validatePrincipal(requester);
        if (request == null || request.actionType() == null || request.actionType().isBlank()
                || request.payload() == null || request.payload().isBlank()) {
            throw new IllegalArgumentException("Valid actionType and JSON payload are required.");
        }
        String normalizedActionType = request.actionType().trim();
        String normalizedPayload = request.payload().trim();
        if (LeaveRequestPayloadValidator.ACTION_TYPE.equals(normalizedActionType)) {
            LeaveRequestPayload validated = LeaveRequestPayloadValidator.parseAndValidate(normalizedPayload);
            normalizedPayload = LeaveRequestPayloadValidator.toCanonicalJson(validated);
        } else {
            validateJsonObject(normalizedPayload);
        }

        final String finalActionType = normalizedActionType;
        final String finalPayload = normalizedPayload;
        long startedNanos = System.nanoTime();
        ApprovalRequest created = transactionOperations.execute(status -> {
            ApprovalRequest draft = approvalRepository.createDraft(
                    requester.userId(),
                    finalActionType,
                    finalPayload);
            if (draft == null) {
                throw new IllegalStateException("Failed to create approval draft.");
            }
            recordAudit(requester, "HITL_DRAFT:" + draft.actionType(),
                    "id=" + draft.id() + ",status=" + draft.status(), startedNanos);
            return draft;
        });
        if (created == null) {
            throw new IllegalStateException("Failed to create approval draft.");
        }
        return created;
    }

    public ApprovalRequest getById(long requestId, AssistantUserPrincipal viewer) {
        validatePrincipal(viewer);
        ApprovalRequest found = approvalRepository.findById(requestId)
                .orElseThrow(() -> new ApprovalNotFoundException(requestId));
        if (!Objects.equals(found.requesterId(), viewer.userId())) {
            if (viewer.roleLevel() < MIN_APPROVER_ROLE_LEVEL) {
                throw new AccessDeniedException("Insufficient permissions to view approval request.");
            }
            validateDepartmentScope(viewer, found.requesterId());
        }
        return found;
    }

    public ApprovalRequest approve(long requestId, ApprovalDecisionRequest decision, AssistantUserPrincipal reviewer) {
        return transition(requestId, ApprovalStatus.APPROVED, decision, reviewer);
    }

    public ApprovalRequest reject(long requestId, ApprovalDecisionRequest decision, AssistantUserPrincipal reviewer) {
        return transition(requestId, ApprovalStatus.REJECTED, decision, reviewer);
    }

    private ApprovalRequest transition(
            long requestId,
            ApprovalStatus targetStatus,
            ApprovalDecisionRequest decision,
            AssistantUserPrincipal reviewer) {
        long startedNanos = System.nanoTime();
        ApprovalRequest updated;
        try {
            validatePrincipal(reviewer);
            if (reviewer.roleLevel() < MIN_APPROVER_ROLE_LEVEL) {
                throw new AccessDeniedException("Insufficient role level to review approval requests.");
            }
            String comment = decision == null || decision.comment() == null || decision.comment().isBlank()
                    ? null
                    : decision.comment().trim();
            updated = transactionOperations.execute(status -> {
                ApprovalRequest current = approvalRepository.findByIdForUpdate(requestId)
                        .orElseThrow(() -> new ApprovalNotFoundException(requestId));
                if (Objects.equals(current.requesterId(), reviewer.userId())) {
                    throw new AccessDeniedException("Requester cannot review their own approval request.");
                }
                validateDepartmentScope(reviewer, current.requesterId());
                if (current.status() != ApprovalStatus.PENDING) {
                    throw new IllegalStateException("Approval request is already " + current.status() + ".");
                }
                ApprovalRequest transitioned = approvalRepository.transitionIfPending(
                                requestId, targetStatus, reviewer.userId(), comment)
                        .orElseThrow(() -> new IllegalStateException("Concurrent state transition detected."));
                if (targetStatus == ApprovalStatus.APPROVED) {
                    actionExecutor.execute(transitioned);
                }
                recordAudit(reviewer, "HITL_" + targetStatus.name() + ":" + transitioned.actionType(),
                        "id=" + transitioned.id() + ",status=" + transitioned.status(), startedNanos);
                return transitioned;
            });
        } catch (RuntimeException ex) {
            if (failureAuditService != null) {
                long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
                try {
                    failureAuditService.recordFailure(
                            reviewer, requestId, targetStatus, ex.getClass().getSimpleName(), latencyMs);
                } catch (RuntimeException auditEx) {
                    ex.addSuppressed(auditEx);
                }
            }
            throw ex;
        }

        if (updated == null) {
            throw new IllegalStateException("Failed to transition approval request inside transaction.");
        }
        return updated;
    }

    private void validateDepartmentScope(AssistantUserPrincipal actor, long requesterId) {
        if (actor.roleLevel() >= EXECUTIVE_APPROVER_ROLE_LEVEL
                || "ALL".equalsIgnoreCase(actor.deptCode())) {
            return;
        }
        String requesterDept = approvalRepository.findRequesterDeptCode(requesterId).orElse(null);
        if (requesterDept == null || actor.deptCode() == null
                || !requesterDept.equalsIgnoreCase(actor.deptCode())) {
            throw new AccessDeniedException("Department scope mismatch for approval request.");
        }
    }

    private static void validatePrincipal(AssistantUserPrincipal principal) {
        if (principal == null || principal.userId() == null
                || principal.username() == null || principal.username().isBlank()
                || principal.deptCode() == null || principal.deptCode().isBlank()) {
            throw new IllegalArgumentException("Authenticated user principal requires userId, username, and deptCode.");
        }
    }

    private static void validateJsonObject(String payload) {
        try {
            JsonParserFactory.getJsonParser().parseMap(payload);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Approval payload must be a valid JSON object.", ex);
        }
    }

    private void recordAudit(
            AssistantUserPrincipal principal,
            String actionSummary,
            String resultSummary,
            long startedNanos) {
        long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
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
    }
}
