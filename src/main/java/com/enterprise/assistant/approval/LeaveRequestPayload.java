package com.enterprise.assistant.approval;

import java.math.BigDecimal;

/**
 * Validated payload for a {@code LEAVE_REQUEST} HITL approval action.
 */
public record LeaveRequestPayload(int leaveYear, BigDecimal days, String reason) {}
