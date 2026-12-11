package com.enterprise.assistant.approval;

/**
 * Executes the business side effect of an approved HITL request inside the approval transaction.
 */
public interface ApprovalActionExecutor {
    void execute(ApprovalRequest approvedRequest);
}
