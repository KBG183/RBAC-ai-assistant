package com.enterprise.assistant.rag;

import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/rag/documents")
public class DocumentAdminController {
    private final DocumentUploadService uploadService;
    private final DocumentUploadAuditService auditService;

    public DocumentAdminController(
            DocumentUploadService uploadService,
            DocumentUploadAuditService auditService) {
        this.uploadService = Objects.requireNonNull(uploadService, "uploadService is required");
        this.auditService = Objects.requireNonNull(auditService, "auditService is required");
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<DocumentUploadResponse> upload(
            @RequestPart("file") MultipartFile file,
            @RequestParam("title") String title,
            @RequestParam("allowedDept") String allowedDept,
            @RequestParam("minRoleLevel") int minRoleLevel,
            @AuthenticationPrincipal AssistantUserPrincipal principal) {
        if (principal == null || principal.userId() == null
                || principal.username() == null || principal.username().isBlank()
                || principal.deptCode() == null || principal.deptCode().isBlank()
                || principal.roleLevel() < 0) {
            auditService.recordFailure(null, DocumentUploadFailureCode.INVALID_PARAM_TYPE, 0L);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication is required.");
        }
        DocumentUploadResponse response = uploadService.upload(file, title, allowedDept, minRoleLevel, principal);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @ExceptionHandler(DocumentUploadException.class)
    public ResponseEntity<ErrorResponse> handleUploadException(
            DocumentUploadException ex,
            @AuthenticationPrincipal AssistantUserPrincipal principal) {
        if (!ex.isAudited()) {
            auditService.recordFailure(principal, ex.code(), 0L);
        }
        return ResponseEntity.status(ex.status())
                .body(new ErrorResponse(ex.code().name(), ex.getMessage()));
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ErrorResponse> handleMissingPart(
            MissingServletRequestPartException ex,
            @AuthenticationPrincipal AssistantUserPrincipal principal) {
        auditService.recordFailure(principal, DocumentUploadFailureCode.MISSING_PART, 0L);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse(DocumentUploadFailureCode.MISSING_PART.name(),
                        "Required multipart file part is missing."));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ErrorResponse> handleMissingParam(
            MissingServletRequestParameterException ex,
            @AuthenticationPrincipal AssistantUserPrincipal principal) {
        auditService.recordFailure(principal, DocumentUploadFailureCode.MISSING_PARAM, 0L);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse(DocumentUploadFailureCode.MISSING_PARAM.name(),
                        "Required request parameter is missing."));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleTypeMismatch(
            MethodArgumentTypeMismatchException ex,
            @AuthenticationPrincipal AssistantUserPrincipal principal) {
        auditService.recordFailure(principal, DocumentUploadFailureCode.INVALID_PARAM_TYPE, 0L);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse(DocumentUploadFailureCode.INVALID_PARAM_TYPE.name(),
                        "Request parameter has invalid type."));
    }

    public record ErrorResponse(String code, String message) {}
}
