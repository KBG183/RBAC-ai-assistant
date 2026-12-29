package com.enterprise.assistant.audit;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * Read model for audit log queries.
 * Non-admin callers receive metadata-only records to avoid re-exposing historical sensitive content
 * after role or department changes.
 */
public record AuditLogSummaryResponse(
        long id,
        Long userId,
        String username,
        String deptCode,
        int roleLevel,
        String queryText,
        List<Long> referencedChunkIds,
        String responseText,
        String modelProvider,
        String modelName,
        Long latencyMs,
        OffsetDateTime createdAt,
        boolean redacted) {

    public static AuditLogSummaryResponse redactedCopy(AuditLogSummaryResponse raw) {
        return new AuditLogSummaryResponse(
                raw.id(),
                raw.userId(),
                raw.username(),
                raw.deptCode(),
                raw.roleLevel(),
                "[REDACTED]",
                List.of(),
                "[REDACTED]",
                raw.modelProvider(),
                raw.modelName(),
                raw.latencyMs(),
                raw.createdAt(),
                true);
    }
}
