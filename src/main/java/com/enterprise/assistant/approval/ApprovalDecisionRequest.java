package com.enterprise.assistant.approval;

import jakarta.validation.constraints.Size;

/**
 * Reviewer decision comment for approving or rejecting an approval request.
 */
public record ApprovalDecisionRequest(@Size(max = 1000) String comment) {}
