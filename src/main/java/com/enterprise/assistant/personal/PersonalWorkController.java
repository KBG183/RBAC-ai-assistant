package com.enterprise.assistant.personal;

import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * REST endpoints for authenticated users to query their own payroll statements and leave balances.
 * User identity is derived strictly from the server-verified {@link AssistantUserPrincipal}.
 */
@RestController
@RequestMapping("/api/personal")
@PreAuthorize("isAuthenticated()")
public class PersonalWorkController {
    private final PersonalWorkService personalWorkService;

    public PersonalWorkController(PersonalWorkService personalWorkService) {
        this.personalWorkService = personalWorkService;
    }

    @GetMapping("/payrolls/recent")
    public List<PayrollResponse> getRecentPayrolls(
            @RequestParam(defaultValue = "6") int limit,
            @AuthenticationPrincipal AssistantUserPrincipal principal) {
        requirePrincipal(principal, "PERSONAL_PAYROLL_LIST");
        return personalWorkService.getRecentPayrolls(principal, limit);
    }

    @GetMapping("/payrolls/{payMonth}")
    public PayrollResponse getPayrollByMonth(
            @PathVariable String payMonth,
            @AuthenticationPrincipal AssistantUserPrincipal principal) {
        requirePrincipal(principal, "PERSONAL_PAYROLL_GET");
        return personalWorkService.getPayrollByMonth(principal, payMonth);
    }

    @GetMapping("/leave-balances/{leaveYear}")
    public LeaveBalanceResponse getLeaveBalanceByYear(
            @PathVariable int leaveYear,
            @AuthenticationPrincipal AssistantUserPrincipal principal) {
        requirePrincipal(principal, "PERSONAL_LEAVE_BALANCE_GET");
        return personalWorkService.getLeaveBalanceByYear(principal, leaveYear);
    }

    @ExceptionHandler(PersonalRecordNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ErrorResponse handleNotFound(PersonalRecordNotFoundException ex) {
        return new ErrorResponse(ex.getMessage());
    }

    @ExceptionHandler(AccessDeniedException.class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    public ErrorResponse handleForbidden(AccessDeniedException ex) {
        return new ErrorResponse("Access denied.");
    }

    @ExceptionHandler(AuditLoggingFailureException.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public ErrorResponse handleAuditFailure(AuditLoggingFailureException ex) {
        return new ErrorResponse("Mandatory audit logging failed.");
    }

    private void requirePrincipal(AssistantUserPrincipal principal, String operation) {
        if (principal == null) {
            personalWorkService.recordUnauthorizedAccess(operation);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication is required.");
        }
    }

    public record ErrorResponse(String message) {}
}
