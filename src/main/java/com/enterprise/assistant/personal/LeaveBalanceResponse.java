package com.enterprise.assistant.personal;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/**
 * Allowlisted API response DTO for a user's annual leave balance.
 * Excludes internal surrogate keys and user identifiers.
 */
public record LeaveBalanceResponse(
        int leaveYear,
        BigDecimal totalDays,
        BigDecimal usedDays,
        BigDecimal remainingDays,
        OffsetDateTime updatedAt) {

    public static LeaveBalanceResponse from(LeaveBalance balance) {
        return new LeaveBalanceResponse(
                balance.leaveYear(),
                balance.totalDays(),
                balance.usedDays(),
                balance.remainingDays(),
                balance.updatedAt());
    }
}
