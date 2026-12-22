package com.enterprise.assistant.rag;

import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.util.Objects;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

/**
 * Global exception advice handling multipart failures raised by DispatcherServlet
 * before controller selection so mandatory audit logs are recorded fail-closed.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class DocumentUploadExceptionAdvice {
    private final ObjectProvider<DocumentUploadAuditService> auditServiceProvider;

    public DocumentUploadExceptionAdvice(ObjectProvider<DocumentUploadAuditService> auditServiceProvider) {
        this.auditServiceProvider = Objects.requireNonNull(auditServiceProvider, "auditServiceProvider is required");
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<DocumentAdminController.ErrorResponse> handleMaxUploadSize(
            MaxUploadSizeExceededException ex) {
        requireAuditService().recordFailure(currentPrincipal(), DocumentUploadFailureCode.FILE_TOO_LARGE, 0L);
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
                .body(new DocumentAdminController.ErrorResponse(
                        DocumentUploadFailureCode.FILE_TOO_LARGE.name(),
                        "Uploaded file exceeds maximum allowed size."));
    }

    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<DocumentAdminController.ErrorResponse> handleMultipartException(
            MultipartException ex) {
        requireAuditService().recordFailure(currentPrincipal(), DocumentUploadFailureCode.MALFORMED_MULTIPART, 0L);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new DocumentAdminController.ErrorResponse(
                        DocumentUploadFailureCode.MALFORMED_MULTIPART.name(),
                        "Malformed multipart request."));
    }

    private DocumentUploadAuditService requireAuditService() {
        DocumentUploadAuditService service = auditServiceProvider.getIfAvailable();
        if (service == null) {
            throw new IllegalStateException("Mandatory DocumentUploadAuditService bean is unavailable.");
        }
        return service;
    }

    private static AssistantUserPrincipal currentPrincipal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof AssistantUserPrincipal principal) {
            return principal;
        }
        return null;
    }
}
