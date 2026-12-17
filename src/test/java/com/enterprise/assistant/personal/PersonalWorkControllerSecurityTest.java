package com.enterprise.assistant.personal;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.audit.BindingFailureAuditAdvice;
import com.enterprise.assistant.config.SecurityConfig;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import com.enterprise.assistant.security.DatabaseUserDetailsService;
import com.enterprise.assistant.security.UserAccountRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@WebMvcTest(PersonalWorkController.class)
@Import({
    SecurityConfig.class,
    DatabaseUserDetailsService.class,
    BindingFailureAuditAdvice.class,
    PersonalWorkControllerSecurityTest.MethodSecurityProbeConfig.class
})
class PersonalWorkControllerSecurityTest {
    @Autowired MockMvc mvc;
    @Autowired BCryptPasswordEncoder encoder;
    @MockitoBean PersonalWorkService personalWorkService;
    @MockitoBean UserAccountRepository accounts;
    @MockitoBean AuditLogRepository auditLogRepository;

    @Test
    void anonymousRequestsRequireAuthenticationAndRecordAudit() throws Exception {
        mvc.perform(get("/api/personal/payrolls/recent"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/personal/leave-balances/2026"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(personalWorkService);
        verify(auditLogRepository).insert(
                isNull(), eq("[ANONYMOUS]"), eq("[UNKNOWN]"), eq(0),
                eq("AUTH_REQUIRED:PERSONAL_PAYROLL_LIST"), eq(List.of()),
                eq("[ERROR] Unauthorized"), eq("spring-security"), eq("none"), anyLong());
        verify(auditLogRepository).insert(
                isNull(), eq("[ANONYMOUS]"), eq("[UNKNOWN]"), eq(0),
                eq("AUTH_REQUIRED:PERSONAL_LEAVE_BALANCE_GET"), eq(List.of()),
                eq("[ERROR] Unauthorized"), eq("spring-security"), eq("none"), anyLong());
    }

    @Test
    void invalidBasicCredentialsAreAuditedWithAllowlistedOperation() throws Exception {
        var alice = new AssistantUserPrincipal(11L, "alice", encoder.encode("password"), "SALES", 10, "USER");
        when(accounts.findByUsername("alice")).thenReturn(Optional.of(alice));

        mvc.perform(get("/api/personal/payrolls/2026-12").with(httpBasic("alice", "wrong-password")))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(personalWorkService);
        verify(auditLogRepository).insert(
                isNull(), eq("[ANONYMOUS]"), eq("[UNKNOWN]"), eq(0),
                eq("AUTH_REQUIRED:PERSONAL_PAYROLL_GET"), eq(List.of()),
                eq("[ERROR] Unauthorized"), eq("spring-security"), eq("none"), anyLong());
    }

    @Test
    void anonymousOrInvalidCredentialsWhenAuditUnavailableReturnInternalServerError() throws Exception {
        doThrow(new IllegalStateException("audit db down"))
                .when(auditLogRepository).insert(
                        isNull(), anyString(), anyString(), eq(0),
                        anyString(), anyList(), anyString(), anyString(), anyString(), anyLong());

        mvc.perform(get("/api/personal/payrolls/recent"))
                .andExpect(status().isInternalServerError());

        var alice = new AssistantUserPrincipal(11L, "alice", encoder.encode("password"), "SALES", 10, "USER");
        when(accounts.findByUsername("alice")).thenReturn(Optional.of(alice));
        mvc.perform(get("/api/personal/payrolls/2026-12").with(httpBasic("alice", "wrong-password")))
                .andExpect(status().isInternalServerError());
    }

    @Test
    void authenticatedUserGetsOwnPayrollWithoutInternalUserId() throws Exception {
        var alice = new AssistantUserPrincipal(11L, "alice", encoder.encode("password"), "SALES", 10, "USER");
        when(accounts.findByUsername("alice")).thenReturn(Optional.of(alice));
        when(personalWorkService.getPayrollByMonth(eq(alice), eq("2026-12")))
                .thenReturn(new PayrollResponse(
                        "2026-12", 5_000_000L, 200_000L, 500_000L, 4_700_000L,
                        "KRW", LocalDate.of(2026, 12, 25)));

        mvc.perform(get("/api/personal/payrolls/2026-12").with(httpBasic("alice", "password")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payMonth").value("2026-12"))
                .andExpect(jsonPath("$.netSalary").value(4700000))
                .andExpect(jsonPath("$.userId").doesNotExist())
                .andExpect(jsonPath("$.id").doesNotExist());

        verify(personalWorkService).getPayrollByMonth(eq(alice), eq("2026-12"));
    }

    @Test
    void authenticatedUserGetsOwnLeaveBalance() throws Exception {
        var alice = new AssistantUserPrincipal(11L, "alice", encoder.encode("password"), "SALES", 10, "USER");
        when(accounts.findByUsername("alice")).thenReturn(Optional.of(alice));
        when(personalWorkService.getLeaveBalanceByYear(eq(alice), eq(2026)))
                .thenReturn(new LeaveBalanceResponse(
                        2026, new BigDecimal("15.00"), new BigDecimal("2.00"),
                        new BigDecimal("13.00"), OffsetDateTime.now()));

        mvc.perform(get("/api/personal/leave-balances/2026").with(httpBasic("alice", "password")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.leaveYear").value(2026))
                .andExpect(jsonPath("$.remainingDays").value(13.0))
                .andExpect(jsonPath("$.userId").doesNotExist());
    }

    @Test
    void recentPayrollsReturnsListForOwner() throws Exception {
        var alice = new AssistantUserPrincipal(11L, "alice", encoder.encode("password"), "SALES", 10, "USER");
        when(accounts.findByUsername("alice")).thenReturn(Optional.of(alice));
        when(personalWorkService.getRecentPayrolls(eq(alice), eq(6)))
                .thenReturn(List.of(new PayrollResponse(
                        "2026-12", 5_000_000L, 0L, 500_000L, 4_500_000L,
                        "KRW", LocalDate.of(2026, 12, 25))));

        mvc.perform(get("/api/personal/payrolls/recent").with(httpBasic("alice", "password")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].payMonth").value("2026-12"));
    }

    @Test
    void invalidParametersReturnBadRequest() throws Exception {
        var alice = new AssistantUserPrincipal(11L, "alice", encoder.encode("password"), "SALES", 10, "USER");
        when(accounts.findByUsername("alice")).thenReturn(Optional.of(alice));
        when(personalWorkService.getPayrollByMonth(eq(alice), eq("2026-13")))
                .thenThrow(new IllegalArgumentException("payMonth must match YYYY-MM format."));

        mvc.perform(get("/api/personal/payrolls/2026-13").with(httpBasic("alice", "password")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("payMonth must match YYYY-MM format."));

        mvc.perform(get("/api/personal/leave-balances/not-a-year").with(httpBasic("alice", "password")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Invalid request parameter: leaveYear."));

        verify(auditLogRepository).insert(
                eq(11L), eq("user#11"), eq("SALES"), eq(10),
                eq("BINDING_FAILURE:leaveYear"), eq(List.of()),
                eq("[ERROR] MethodArgumentTypeMismatchException"), eq("mvc-binding-audit"), eq("none"), anyLong());
    }

    @Test
    void missingRecordReturnsNotFoundAndOwnershipMismatchReturnsForbidden() throws Exception {
        var alice = new AssistantUserPrincipal(11L, "alice", encoder.encode("password"), "SALES", 10, "USER");
        when(accounts.findByUsername("alice")).thenReturn(Optional.of(alice));
        when(personalWorkService.getPayrollByMonth(eq(alice), eq("2025-01")))
                .thenThrow(new PersonalRecordNotFoundException("Payroll record not found for month 2025-01."));
        when(personalWorkService.getLeaveBalanceByYear(eq(alice), eq(2026)))
                .thenThrow(new AccessDeniedException("Access denied: personal record ownership mismatch."));

        mvc.perform(get("/api/personal/payrolls/2025-01").with(httpBasic("alice", "password")))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/personal/leave-balances/2026").with(httpBasic("alice", "password")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Access denied."));
    }

    @Test
    void bindingFailureWhenAuditUnavailableReturnsInternalServerError() throws Exception {
        var alice = new AssistantUserPrincipal(11L, "alice", encoder.encode("password"), "SALES", 10, "USER");
        when(accounts.findByUsername("alice")).thenReturn(Optional.of(alice));
        doThrow(new IllegalStateException("db down"))
                .when(auditLogRepository).insert(
                        eq(11L), eq("user#11"), eq("SALES"), eq(10),
                        eq("BINDING_FAILURE:leaveYear"), eq(List.of()),
                        eq("[ERROR] MethodArgumentTypeMismatchException"), eq("mvc-binding-audit"), eq("none"), anyLong());

        mvc.perform(get("/api/personal/leave-balances/not-a-year").with(httpBasic("alice", "password")))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value("Mandatory audit logging failed."));
    }

    @Test
    void methodSecurityEnforcesPreAuthorizeWhenRoleIsInsufficient() throws Exception {
        var alice = new AssistantUserPrincipal(11L, "alice", encoder.encode("password"), "SALES", 10, "USER");
        when(accounts.findByUsername("alice")).thenReturn(Optional.of(alice));

        mvc.perform(get("/api/test/method-security-admin").with(httpBasic("alice", "password")))
                .andExpect(status().isForbidden());
    }

    @TestConfiguration
    static class MethodSecurityProbeConfig {
        @Bean
        MethodSecurityProbeController methodSecurityProbeController() {
            return new MethodSecurityProbeController();
        }
    }

    @RestController
    static class MethodSecurityProbeController {
        @GetMapping("/api/test/method-security-admin")
        @PreAuthorize("hasRole('ADMIN')")
        public String adminOnly() {
            return "ok";
        }
    }
}
