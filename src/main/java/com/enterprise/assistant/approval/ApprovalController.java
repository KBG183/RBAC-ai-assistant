package com.enterprise.assistant.approval;

import com.enterprise.assistant.security.AssistantUserPrincipal;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * REST endpoints for proposing, inspecting, approving, and rejecting HITL actions.
 */
@RestController
@RequestMapping("/api/approvals")
public class ApprovalController {
    private final ApprovalService approvalService;

    public ApprovalController(ApprovalService approvalService) {
        this.approvalService = approvalService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApprovalRequest createDraft(
            @Valid @RequestBody CreateApprovalDraftRequest request,
            @AuthenticationPrincipal AssistantUserPrincipal principal) {
        requirePrincipal(principal);
        return approvalService.createDraft(request, principal);
    }

    @GetMapping("/{id}")
    public ApprovalRequest getById(
            @PathVariable long id,
            @AuthenticationPrincipal AssistantUserPrincipal principal) {
        requirePrincipal(principal);
        return approvalService.getById(id, principal);
    }

    @PostMapping("/{id}/approve")
    public ApprovalRequest approve(
            @PathVariable long id,
            @Valid @RequestBody(required = false) ApprovalDecisionRequest decision,
            @AuthenticationPrincipal AssistantUserPrincipal principal) {
        requirePrincipal(principal);
        return approvalService.approve(id, decision, principal);
    }

    @PostMapping("/{id}/reject")
    public ApprovalRequest reject(
            @PathVariable long id,
            @Valid @RequestBody(required = false) ApprovalDecisionRequest decision,
            @AuthenticationPrincipal AssistantUserPrincipal principal) {
        requirePrincipal(principal);
        return approvalService.reject(id, decision, principal);
    }

    @ExceptionHandler(ApprovalNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ErrorResponse handleNotFound(ApprovalNotFoundException ex) {
        return new ErrorResponse(ex.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ErrorResponse handleConflict(IllegalStateException ex) {
        return new ErrorResponse(ex.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse handleBadRequest(IllegalArgumentException ex) {
        return new ErrorResponse(ex.getMessage());
    }

    @ExceptionHandler(UnsupportedOperationException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse handleUnsupportedAction(UnsupportedOperationException ex) {
        return new ErrorResponse(ex.getMessage());
    }

    private static void requirePrincipal(AssistantUserPrincipal principal) {
        if (principal == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication is required.");
        }
    }

    public record ErrorResponse(String message) {}
}
