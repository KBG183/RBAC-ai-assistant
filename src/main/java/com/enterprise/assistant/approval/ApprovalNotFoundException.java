package com.enterprise.assistant.approval;

/**
 * Thrown when an approval request cannot be found by ID.
 */
public class ApprovalNotFoundException extends RuntimeException {
    public ApprovalNotFoundException(long requestId) {
        super("Approval request not found: " + requestId);
    }
}
