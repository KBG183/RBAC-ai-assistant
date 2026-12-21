package com.enterprise.assistant.tool;

import com.enterprise.assistant.approval.ApprovalRequest;
import com.enterprise.assistant.approval.ApprovalStatus;
import com.enterprise.assistant.personal.LeaveBalanceResponse;
import com.enterprise.assistant.personal.PayrollResponse;
import com.enterprise.assistant.rag.RagQueryResponse;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * Typed response DTO returned by {@link AssistantController}.
 * Exposes a minimized draft view to avoid leaking internal user identifiers.
 */
public record AssistantQueryResponse(
        ToolIntent intent,
        String answer,
        RagQueryResponse ragResponse,
        PayrollResponse payroll,
        List<PayrollResponse> payrollList,
        LeaveBalanceResponse leaveBalance,
        ApprovalDraftView approvalDraft) {

    public record ApprovalDraftView(
            long id,
            String actionType,
            ApprovalStatus status,
            OffsetDateTime createdAt) {
        public static ApprovalDraftView from(ApprovalRequest request) {
            return new ApprovalDraftView(
                    request.id(),
                    request.actionType(),
                    request.status(),
                    request.createdAt());
        }
    }
}
