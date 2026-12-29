package com.enterprise.assistant.audit;

import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Read-only audit log query API.
 * ADMIN receives filtered global records; non-ADMIN callers are strictly scoped to their own userId
 * with sensitive query/response bodies redacted.
 */
@RestController
@RequestMapping("/api/audit-logs")
public class AuditLogController {
    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 200;

    private final AuditLogRepository auditLogRepository;

    public AuditLogController(AuditLogRepository auditLogRepository) {
        this.auditLogRepository = Objects.requireNonNull(auditLogRepository, "auditLogRepository is required");
    }

    @GetMapping
    public List<AuditLogSummaryResponse> list(
            @RequestParam(required = false) String username,
            @RequestParam(required = false) String deptCode,
            @RequestParam(required = false, defaultValue = "50") int limit,
            @AuthenticationPrincipal AssistantUserPrincipal principal) {
        if (principal == null || principal.userId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication is required.");
        }
        int boundedLimit = validateAndNormalizeLimit(limit);
        boolean isAdmin = "ADMIN".equalsIgnoreCase(principal.roleName());
        if (isAdmin) {
            String userFilter = normalizeFilter(username);
            String deptFilter = normalizeFilter(deptCode);
            return auditLogRepository.findForAdmin(userFilter, deptFilter, boundedLimit);
        }
        // Hard-ignore client-supplied username/deptCode for non-admin callers to prevent IDOR.
        return auditLogRepository.findByUserId(principal.userId(), boundedLimit).stream()
                .map(AuditLogSummaryResponse::redactedCopy)
                .toList();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse handleBadRequest(IllegalArgumentException ex) {
        return new ErrorResponse(ex.getMessage());
    }

    private static int validateAndNormalizeLimit(int limit) {
        if (limit <= 0) {
            return DEFAULT_LIMIT;
        }
        if (limit > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIMIT + ".");
        }
        return limit;
    }

    private static String normalizeFilter(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    public record ErrorResponse(String message) {}
}
