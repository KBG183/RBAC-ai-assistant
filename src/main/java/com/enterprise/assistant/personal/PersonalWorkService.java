package com.enterprise.assistant.personal;

import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Application service for personal payroll and leave balance queries.
 * Enforces server-side principal ownership (IDOR prevention) and records every access attempt to audit logs.
 */
@Service
public class PersonalWorkService {
    public static final int DEFAULT_PAYROLL_LIMIT = 6;
    public static final int MAX_PAYROLL_LIMIT = 24;
    private static final int MIN_YEAR = 2000;
    private static final int MAX_YEAR = 2100;
    private static final Pattern PAY_MONTH_PATTERN = Pattern.compile("^\\d{4}-(0[1-9]|1[0-2])$");
    private static final String AUDIT_PROVIDER = "personal-work-service";
    private static final String AUDIT_MODEL = "none";

    private final PersonalWorkRepository repository;
    private final AuditLogRepository auditLogs;

    public PersonalWorkService(PersonalWorkRepository repository, AuditLogRepository auditLogs) {
        this.repository = Objects.requireNonNull(repository, "repository is required");
        this.auditLogs = Objects.requireNonNull(auditLogs, "auditLogs is required");
    }

    public PayrollResponse getPayrollByMonth(AssistantUserPrincipal principal, String payMonth) {
        return getPayrollByMonth(principal, principal != null && principal.userId() != null ? principal.userId() : -1L, payMonth);
    }

    public PayrollResponse getPayrollByMonth(
            AssistantUserPrincipal principal, long targetUserId, String payMonth) {
        long startedNanos = System.nanoTime();
        String auditAction = "PERSONAL_PAYROLL_GET";
        String auditResult = "[UNCOMPLETED]";
        RuntimeException primaryFailure = null;
        try {
            validatePrincipal(principal);
            assertOwnership(principal, targetUserId);
            String normalizedMonth = validatePayMonth(payMonth);
            auditAction = "PERSONAL_PAYROLL_GET:" + normalizedMonth;

            PayrollRecord record = repository.findPayrollByUserAndMonth(principal.userId(), normalizedMonth)
                    .orElseThrow(() -> new PersonalRecordNotFoundException(
                            "Payroll record not found for month " + normalizedMonth + "."));
            assertOwnership(principal, record.userId());

            auditResult = "PAYROLL_FOUND:payMonth=" + normalizedMonth;
            return PayrollResponse.from(record);
        } catch (RuntimeException ex) {
            primaryFailure = ex;
            auditResult = "[ERROR] " + ex.getClass().getSimpleName();
            throw ex;
        } finally {
            recordAudit(principal, auditAction, auditResult, startedNanos, primaryFailure);
        }
    }

    public List<PayrollResponse> getRecentPayrolls(AssistantUserPrincipal principal, int limit) {
        return getRecentPayrolls(principal, principal != null && principal.userId() != null ? principal.userId() : -1L, limit);
    }

    public List<PayrollResponse> getRecentPayrolls(
            AssistantUserPrincipal principal, long targetUserId, int limit) {
        long startedNanos = System.nanoTime();
        String auditAction = "PERSONAL_PAYROLL_LIST";
        String auditResult = "[UNCOMPLETED]";
        RuntimeException primaryFailure = null;
        try {
            validatePrincipal(principal);
            assertOwnership(principal, targetUserId);
            validateLimit(limit);
            auditAction = "PERSONAL_PAYROLL_LIST:limit=" + limit;

            List<PayrollRecord> records = repository.findRecentPayrollsByUser(principal.userId(), limit);
            for (PayrollRecord record : records) {
                assertOwnership(principal, record.userId());
            }

            auditResult = "PAYROLL_LIST_FOUND:count=" + records.size();
            return records.stream().map(PayrollResponse::from).toList();
        } catch (RuntimeException ex) {
            primaryFailure = ex;
            auditResult = "[ERROR] " + ex.getClass().getSimpleName();
            throw ex;
        } finally {
            recordAudit(principal, auditAction, auditResult, startedNanos, primaryFailure);
        }
    }

    public LeaveBalanceResponse getLeaveBalanceByYear(AssistantUserPrincipal principal, int leaveYear) {
        return getLeaveBalanceByYear(
                principal, principal != null && principal.userId() != null ? principal.userId() : -1L, leaveYear);
    }

    public LeaveBalanceResponse getLeaveBalanceByYear(
            AssistantUserPrincipal principal, long targetUserId, int leaveYear) {
        long startedNanos = System.nanoTime();
        String auditAction = "PERSONAL_LEAVE_BALANCE_GET";
        String auditResult = "[UNCOMPLETED]";
        RuntimeException primaryFailure = null;
        try {
            validatePrincipal(principal);
            assertOwnership(principal, targetUserId);
            validateLeaveYear(leaveYear);
            auditAction = "PERSONAL_LEAVE_BALANCE_GET:" + leaveYear;

            LeaveBalance balance = repository.findLeaveBalanceByUserAndYear(principal.userId(), leaveYear)
                    .orElseThrow(() -> new PersonalRecordNotFoundException(
                            "Leave balance not found for year " + leaveYear + "."));
            assertOwnership(principal, balance.userId());

            auditResult = "LEAVE_BALANCE_FOUND:leaveYear=" + leaveYear;
            return LeaveBalanceResponse.from(balance);
        } catch (RuntimeException ex) {
            primaryFailure = ex;
            auditResult = "[ERROR] " + ex.getClass().getSimpleName();
            throw ex;
        } finally {
            recordAudit(principal, auditAction, auditResult, startedNanos, primaryFailure);
        }
    }

    public void recordUnauthorizedAccess(String operation) {
        long startedNanos = System.nanoTime();
        String safeOp = (operation != null && operation.matches("[A-Za-z0-9_]+"))
                ? operation
                : "PERSONAL_UNKNOWN";
        recordAudit(
                null,
                safeOp,
                "[ERROR] Unauthorized",
                startedNanos,
                null);
    }

    public void recordBindingFailure(AssistantUserPrincipal principal, String parameterName) {
        long startedNanos = System.nanoTime();
        String safeParam = (parameterName != null && parameterName.matches("[A-Za-z0-9_]+"))
                ? parameterName
                : "unknown";
        recordAudit(
                principal,
                "PERSONAL_BINDING_FAILURE:" + safeParam,
                "[ERROR] MethodArgumentTypeMismatchException",
                startedNanos,
                null);
    }

    static void assertOwnership(AssistantUserPrincipal principal, long targetUserId) {
        if (principal == null || principal.userId() == null || principal.userId() <= 0
                || targetUserId <= 0 || principal.userId().longValue() != targetUserId) {
            throw new AccessDeniedException("Access denied: personal record ownership mismatch.");
        }
    }

    private static void validatePrincipal(AssistantUserPrincipal principal) {
        if (principal == null || principal.userId() == null || principal.userId() <= 0
                || principal.username() == null || principal.username().isBlank()
                || principal.deptCode() == null || principal.deptCode().isBlank()
                || principal.roleLevel() <= 0) {
            throw new IllegalArgumentException(
                    "Authenticated user principal requires positive userId, username, deptCode, and positive roleLevel.");
        }
    }

    private static String validatePayMonth(String payMonth) {
        if (payMonth == null || !PAY_MONTH_PATTERN.matcher(payMonth.trim()).matches()) {
            throw new IllegalArgumentException("payMonth must match YYYY-MM format.");
        }
        return payMonth.trim();
    }

    private static void validateLeaveYear(int leaveYear) {
        if (leaveYear < MIN_YEAR || leaveYear > MAX_YEAR) {
            throw new IllegalArgumentException("leaveYear must be between 2000 and 2100.");
        }
    }

    private static void validateLimit(int limit) {
        if (limit < 1 || limit > MAX_PAYROLL_LIMIT) {
            throw new IllegalArgumentException(
                    "limit must be between 1 and " + MAX_PAYROLL_LIMIT + ".");
        }
    }

    private void recordAudit(
            AssistantUserPrincipal principal,
            String actionSummary,
            String resultSummary,
            long startedNanos,
            RuntimeException primaryFailure) {
        long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
        Long auditUserId = principal != null ? principal.userId() : null;
        String auditUsername = (principal != null && principal.userId() != null && principal.userId() > 0)
                ? "user#" + principal.userId()
                : "[ANONYMOUS]";
        String auditDeptCode = (principal != null && principal.deptCode() != null && !principal.deptCode().isBlank())
                ? principal.deptCode()
                : "[UNKNOWN]";
        int auditRoleLevel = principal != null ? principal.roleLevel() : 0;

        try {
            auditLogs.insert(
                    auditUserId,
                    auditUsername,
                    auditDeptCode,
                    auditRoleLevel,
                    actionSummary,
                    List.of(),
                    resultSummary,
                    AUDIT_PROVIDER,
                    AUDIT_MODEL,
                    latencyMs);
        } catch (RuntimeException auditEx) {
            AuditLoggingFailureException failure = new AuditLoggingFailureException(
                    "Mandatory audit logging failed.", auditEx);
            if (primaryFailure != null) {
                failure.addSuppressed(primaryFailure);
            }
            throw failure;
        }
    }
}
