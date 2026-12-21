package com.enterprise.assistant.audit;

import com.enterprise.assistant.approval.ApprovalController;
import com.enterprise.assistant.personal.PersonalWorkController;
import com.enterprise.assistant.rag.RagController;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import com.enterprise.assistant.tool.AssistantController;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Centralized fail-closed audit advice for MVC parameter binding and malformed payload failures.
 * Never logs raw user-supplied parameter values or payload bodies.
 */
@RestControllerAdvice(assignableTypes = {
        PersonalWorkController.class,
        ApprovalController.class,
        RagController.class,
        AssistantController.class
})
public class BindingFailureAuditAdvice {
    private static final String AUDIT_PROVIDER = "mvc-binding-audit";
    private static final String AUDIT_MODEL = "none";

    private final AuditLogRepository auditLogs;

    public BindingFailureAuditAdvice(AuditLogRepository auditLogs) {
        this.auditLogs = Objects.requireNonNull(auditLogs, "auditLogs is required");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleTypeMismatch(
            MethodArgumentTypeMismatchException ex,
            @AuthenticationPrincipal AssistantUserPrincipal principal) {
        String safeParam = (ex.getName() != null && ex.getName().matches("[A-Za-z0-9_]+"))
                ? ex.getName()
                : "unknown";
        if (!tryRecordAudit(principal, "BINDING_FAILURE:" + safeParam, "[ERROR] MethodArgumentTypeMismatchException")) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(new ErrorResponse("Mandatory audit logging failed."));
        }
        return ResponseEntity.badRequest()
                .body(new ErrorResponse("Invalid request parameter: " + safeParam + "."));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadablePayload(
            HttpMessageNotReadableException ex,
            @AuthenticationPrincipal AssistantUserPrincipal principal) {
        if (!tryRecordAudit(principal, "BINDING_FAILURE:malformed_json", "[ERROR] HttpMessageNotReadableException")) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(new ErrorResponse("Mandatory audit logging failed."));
        }
        return ResponseEntity.badRequest()
                .body(new ErrorResponse("Malformed request payload."));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ErrorResponse> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.badRequest()
                .body(new ErrorResponse(ex.getMessage()));
    }

    private boolean tryRecordAudit(
            AssistantUserPrincipal principal,
            String actionSummary,
            String resultSummary) {
        Long auditUserId = principal != null ? principal.userId() : null;
        String auditUsername = (principal != null && principal.userId() != null && principal.userId() > 0)
                ? "user#" + principal.userId()
                : "[ANONYMOUS]";
        String auditDeptCode = (principal != null && principal.deptCode() != null && !principal.deptCode().isBlank())
                ? principal.deptCode()
                : "[UNKNOWN]";
        int auditRoleLevel = principal != null ? principal.roleLevel() : 0;

        try {
            auditLogs.insert(
                    auditUserId,
                    auditUsername,
                    auditDeptCode,
                    auditRoleLevel,
                    actionSummary,
                    List.of(),
                    resultSummary,
                    AUDIT_PROVIDER,
                    AUDIT_MODEL,
                    0L);
            return true;
        } catch (RuntimeException auditEx) {
            return false;
        }
    }

    public record ErrorResponse(String message) {}
}
