package com.enterprise.assistant.personal;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/**
 * Immutable domain record representing a user's annual leave balance.
 */
public record LeaveBalance(
        Long id,
        long userId,
        int leaveYear,
        BigDecimal totalDays,
        BigDecimal usedDays,
        BigDecimal remainingDays,
        OffsetDateTime updatedAt) {
}
