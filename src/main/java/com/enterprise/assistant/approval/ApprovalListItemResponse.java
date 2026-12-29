package com.enterprise.assistant.approval;

import java.time.OffsetDateTime;

/**
 * List view DTO for HITL approval tray, including server-computed {@code canDecide} UX hint.
 * Server-side authorization remains authoritative on approve/reject endpoints.
 */
public record ApprovalListItemResponse(
        long id,
        long requesterId,
        String actionType,
        String payload,
        ApprovalStatus status,
        Long reviewerId,
        String reviewComment,
        OffsetDateTime createdAt,
        OffsetDateTime reviewedAt,
        boolean canDecide) {

    public static ApprovalListItemResponse from(ApprovalRequest request, boolean canDecide) {
        return new ApprovalListItemResponse(
                request.id(),
                request.requesterId(),
                request.actionType(),
                request.payload(),
                request.status(),
                request.reviewerId(),
                request.reviewComment(),
                request.createdAt(),
                request.reviewedAt(),
                canDecide);
    }
}
