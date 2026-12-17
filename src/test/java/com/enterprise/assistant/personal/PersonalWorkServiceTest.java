package com.enterprise.assistant.personal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.access.AccessDeniedException;

class PersonalWorkServiceTest {

    private static AssistantUserPrincipal principal(long userId, String username) {
        return new AssistantUserPrincipal(userId, username, "hash", "SALES", 10, "USER");
    }

    @Test
    void getPayrollByMonthReturnsAllowlistedDtoAndAuditsWithoutSensitiveAmounts() {
        PersonalWorkRepository repo = mock(PersonalWorkRepository.class);
        AuditLogRepository audit = mock(AuditLogRepository.class);
        PersonalWorkService service = new PersonalWorkService(repo, audit);

        AssistantUserPrincipal alice = principal(11L, "alice");
        PayrollRecord record = new PayrollRecord(
                100L, 11L, "2026-12", 5_000_000L, 300_000L, 650_000L, 4_650_000L,
                "KRW", LocalDate.of(2026, 12, 25), OffsetDateTime.now());
        when(repo.findPayrollByUserAndMonth(11L, "2026-12")).thenReturn(Optional.of(record));

        PayrollResponse response = service.getPayrollByMonth(alice, "2026-12");

        assertThat(response.payMonth()).isEqualTo("2026-12");
        assertThat(response.netSalary()).isEqualTo(4_650_000L);

        ArgumentCaptor<String> resultCaptor = ArgumentCaptor.forClass(String.class);
        verify(audit).insert(
                eq(11L), eq("user#11"), eq("SALES"), eq(10),
                eq("PERSONAL_PAYROLL_GET:2026-12"), eq(List.of()),
                resultCaptor.capture(), eq("personal-work-service"), eq("none"), anyLong());
        assertThat(resultCaptor.getValue())
                .isEqualTo("PAYROLL_FOUND:payMonth=2026-12")
                .doesNotContain("4650000")
                .doesNotContain("5000000");
    }

    @Test
    void getRecentPayrollsEnforcesLimitBoundsAndReturnsList() {
        PersonalWorkRepository repo = mock(PersonalWorkRepository.class);
        AuditLogRepository audit = mock(AuditLogRepository.class);
        PersonalWorkService service = new PersonalWorkService(repo, audit);

        AssistantUserPrincipal alice = principal(11L, "alice");
        when(repo.findRecentPayrollsByUser(11L, 6)).thenReturn(List.of());

        assertThat(service.getRecentPayrolls(alice, 6)).isEmpty();
        assertThatThrownBy(() -> service.getRecentPayrolls(alice, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.getRecentPayrolls(alice, 25))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void getLeaveBalanceByYearReturnsBalanceAndAudits() {
        PersonalWorkRepository repo = mock(PersonalWorkRepository.class);
        AuditLogRepository audit = mock(AuditLogRepository.class);
        PersonalWorkService service = new PersonalWorkService(repo, audit);

        AssistantUserPrincipal alice = principal(11L, "alice");
        LeaveBalance balance = new LeaveBalance(
                1L, 11L, 2026, new BigDecimal("15.00"), new BigDecimal("3.50"),
                new BigDecimal("11.50"), OffsetDateTime.now());
        when(repo.findLeaveBalanceByUserAndYear(11L, 2026)).thenReturn(Optional.of(balance));

        LeaveBalanceResponse response = service.getLeaveBalanceByYear(alice, 2026);

        assertThat(response.leaveYear()).isEqualTo(2026);
        assertThat(response.remainingDays()).isEqualByComparingTo("11.50");
        verify(audit).insert(
                eq(11L), eq("user#11"), eq("SALES"), eq(10),
                eq("PERSONAL_LEAVE_BALANCE_GET:2026"), eq(List.of()),
                eq("LEAVE_BALANCE_FOUND:leaveYear=2026"), eq("personal-work-service"), eq("none"), anyLong());
    }

    @Test
    void crossUserTargetIdIsBlockedByIdorGuardAndAudited() {
        PersonalWorkRepository repo = mock(PersonalWorkRepository.class);
        AuditLogRepository audit = mock(AuditLogRepository.class);
        PersonalWorkService service = new PersonalWorkService(repo, audit);

        AssistantUserPrincipal alice = principal(11L, "alice");

        assertThatThrownBy(() -> service.getPayrollByMonth(alice, 99L, "2026-12"))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(repo);
        verify(audit).insert(
                eq(11L), eq("user#11"), eq("SALES"), eq(10),
                eq("PERSONAL_PAYROLL_GET"), eq(List.of()),
                eq("[ERROR] AccessDeniedException"), eq("personal-work-service"), eq("none"), anyLong());
    }

    @Test
    void mismatchedRecordOwnerFromRepositoryTriggersIdorGuard() {
        PersonalWorkRepository repo = mock(PersonalWorkRepository.class);
        AuditLogRepository audit = mock(AuditLogRepository.class);
        PersonalWorkService service = new PersonalWorkService(repo, audit);

        AssistantUserPrincipal alice = principal(11L, "alice");
        PayrollRecord leaked = new PayrollRecord(
                100L, 99L, "2026-12", 5_000_000L, 0L, 0L, 5_000_000L,
                "KRW", LocalDate.of(2026, 12, 25), OffsetDateTime.now());
        when(repo.findPayrollByUserAndMonth(11L, "2026-12")).thenReturn(Optional.of(leaked));

        assertThatThrownBy(() -> service.getPayrollByMonth(alice, "2026-12"))
                .isInstanceOf(AccessDeniedException.class);
        verify(audit).insert(
                eq(11L), eq("user#11"), eq("SALES"), eq(10),
                eq("PERSONAL_PAYROLL_GET:2026-12"), eq(List.of()),
                eq("[ERROR] AccessDeniedException"), eq("personal-work-service"), eq("none"), anyLong());
    }

    @Test
    void missingRecordThrowsNotFoundAndRecordsErrorAudit() {
        PersonalWorkRepository repo = mock(PersonalWorkRepository.class);
        AuditLogRepository audit = mock(AuditLogRepository.class);
        PersonalWorkService service = new PersonalWorkService(repo, audit);

        AssistantUserPrincipal alice = principal(11L, "alice");
        when(repo.findLeaveBalanceByUserAndYear(11L, 2026)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getLeaveBalanceByYear(alice, 2026))
                .isInstanceOf(PersonalRecordNotFoundException.class);
        verify(audit).insert(
                eq(11L), eq("user#11"), eq("SALES"), eq(10),
                eq("PERSONAL_LEAVE_BALANCE_GET:2026"), eq(List.of()),
                eq("[ERROR] PersonalRecordNotFoundException"), eq("personal-work-service"), eq("none"), anyLong());
    }

    @Test
    void invalidRoleLevelPrincipalIsRejectedFailClosedAndAudited() {
        PersonalWorkRepository repo = mock(PersonalWorkRepository.class);
        AuditLogRepository audit = mock(AuditLogRepository.class);
        PersonalWorkService service = new PersonalWorkService(repo, audit);

        AssistantUserPrincipal invalidRole = new AssistantUserPrincipal(
                11L, "alice", "hash", "SALES", 0, "USER");

        assertThatThrownBy(() -> service.getPayrollByMonth(invalidRole, "2026-12"))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(repo);
        verify(audit).insert(
                eq(11L), eq("user#11"), eq("SALES"), eq(0),
                eq("PERSONAL_PAYROLL_GET"), eq(List.of()),
                eq("[ERROR] IllegalArgumentException"), eq("personal-work-service"), eq("none"), anyLong());
    }

    @Test
    void recordUnauthorizedAccessAuditsAnonymousAttemptAndFailsClosed() {
        PersonalWorkRepository repo = mock(PersonalWorkRepository.class);
        AuditLogRepository audit = mock(AuditLogRepository.class);
        PersonalWorkService service = new PersonalWorkService(repo, audit);

        service.recordUnauthorizedAccess("PERSONAL_PAYROLL_GET");

        verifyNoInteractions(repo);
        verify(audit).insert(
                eq(null), eq("[ANONYMOUS]"), eq("[UNKNOWN]"), eq(0),
                eq("PERSONAL_PAYROLL_GET"), eq(List.of()),
                eq("[ERROR] Unauthorized"), eq("personal-work-service"), eq("none"), anyLong());
    }

    @Test
    void recordBindingFailureAuditsParameterNameWithoutRawValues() {
        PersonalWorkRepository repo = mock(PersonalWorkRepository.class);
        AuditLogRepository audit = mock(AuditLogRepository.class);
        PersonalWorkService service = new PersonalWorkService(repo, audit);

        AssistantUserPrincipal alice = principal(11L, "alice");
        service.recordBindingFailure(alice, "leaveYear");

        verifyNoInteractions(repo);
        verify(audit).insert(
                eq(11L), eq("user#11"), eq("SALES"), eq(10),
                eq("PERSONAL_BINDING_FAILURE:leaveYear"), eq(List.of()),
                eq("[ERROR] MethodArgumentTypeMismatchException"), eq("personal-work-service"), eq("none"), anyLong());
    }

    @Test
    void auditFailureOnSuccessAndErrorPropagatesAuditLoggingFailureException() {
        PersonalWorkRepository repo = mock(PersonalWorkRepository.class);
        AuditLogRepository audit = mock(AuditLogRepository.class);
        PersonalWorkService service = new PersonalWorkService(repo, audit);

        AssistantUserPrincipal alice = principal(11L, "alice");
        when(repo.findRecentPayrollsByUser(11L, 6)).thenReturn(List.of());
        doThrow(new IllegalStateException("audit db down"))
                .when(audit).insert(anyLong(), anyString(), anyString(), eq(10),
                        anyString(), anyList(), anyString(), anyString(), anyString(), anyLong());

        assertThatThrownBy(() -> service.getRecentPayrolls(alice, 6))
                .isInstanceOf(AuditLoggingFailureException.class)
                .hasCauseInstanceOf(IllegalStateException.class);

        when(repo.findLeaveBalanceByUserAndYear(11L, 2026)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getLeaveBalanceByYear(alice, 2026))
                .isInstanceOf(AuditLoggingFailureException.class)
                .hasCauseInstanceOf(IllegalStateException.class)
                .satisfies(ex -> assertThat(ex.getSuppressed())
                        .hasSize(1)
                        .allMatch(sup -> sup instanceof PersonalRecordNotFoundException));
    }
}
