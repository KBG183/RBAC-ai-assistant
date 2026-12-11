package com.enterprise.assistant.approval;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Client payload for proposing an AI-triggered HITL approval draft.
 */
public record CreateApprovalDraftRequest(
        @NotBlank @Size(max = 100) String actionType,
        @NotBlank @Size(max = 8000) String payload) {}
