package com.enterprise.assistant.rag;

import com.enterprise.assistant.ai.AiProperties;
import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists failure/rejection audit logs for document uploads in an independent
 * {@code REQUIRES_NEW} transaction using fixed enum reason codes only.
 */
@Service
public class DocumentUploadAuditService {
    private final AuditLogRepository auditLogs;
    private final AiProperties aiProperties;

    public DocumentUploadAuditService(AuditLogRepository auditLogs, AiProperties aiProperties) {
        this.auditLogs = Objects.requireNonNull(auditLogs, "auditLogs is required");
        this.aiProperties = Objects.requireNonNull(aiProperties, "aiProperties is required");
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(
            AssistantUserPrincipal actor,
            DocumentUploadFailureCode code,
            long latencyMs) {
        DocumentUploadFailureCode safeCode = code != null ? code : DocumentUploadFailureCode.PERSISTENCE_FAILED;
        auditLogs.insert(
                actor != null ? actor.userId() : null,
                actor != null ? actor.username() : "[ANONYMOUS]",
                actor != null ? actor.deptCode() : "[UNKNOWN]",
                actor != null ? actor.roleLevel() : 0,
                "DOCUMENT_UPLOAD_FAILED:" + safeCode.name(),
                List.of(),
                "[ERROR] " + safeCode.name(),
                aiProperties.provider(),
                aiProperties.embeddingModel(),
                Math.max(0L, latencyMs));
    }
}
