package com.enterprise.assistant.approval;

import java.time.OffsetDateTime;

/**
 * Immutable representation of a persisted HITL approval request.
 */
public record ApprovalRequest(
        long id,
        long requesterId,
        String actionType,
        String payload,
        ApprovalStatus status,
        Long reviewerId,
        String reviewComment,
        OffsetDateTime createdAt,
        OffsetDateTime reviewedAt) {}
