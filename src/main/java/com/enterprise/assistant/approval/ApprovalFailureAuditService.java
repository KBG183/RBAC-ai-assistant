package com.enterprise.assistant.approval;

import com.enterprise.assistant.ai.AiProperties;
import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists failure audit logs in an independent {@code REQUIRES_NEW} transaction
 * so audit records survive business transaction rollbacks.
 */
@Service
public class ApprovalFailureAuditService {
    private final AuditLogRepository auditLogs;
    private final AiProperties aiProperties;

    public ApprovalFailureAuditService(AuditLogRepository auditLogs, AiProperties aiProperties) {
        this.auditLogs = Objects.requireNonNull(auditLogs, "auditLogs is required");
        this.aiProperties = Objects.requireNonNull(aiProperties, "aiProperties is required");
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(
            AssistantUserPrincipal actor,
            long requestId,
            ApprovalStatus targetStatus,
            String failureClass,
            long latencyMs) {
        String actionSummary = "HITL_" + (targetStatus != null ? targetStatus.name() : "UNKNOWN") + "_FAILED:id=" + requestId;
        String safeFailure = (failureClass != null && failureClass.matches("[A-Za-z0-9_]+"))
                ? failureClass
                : "RuntimeException";
        auditLogs.insert(
                actor != null ? actor.userId() : null,
                actor != null ? actor.username() : "[ANONYMOUS]",
                actor != null ? actor.deptCode() : "[UNKNOWN]",
                actor != null ? actor.roleLevel() : 0,
                actionSummary,
                List.of(),
                "[ERROR] " + safeFailure,
                aiProperties.provider(),
                aiProperties.chatModel(),
                Math.max(0L, latencyMs));
    }
}
