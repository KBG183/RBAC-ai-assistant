package com.enterprise.assistant.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.enterprise.assistant.ai.AiProperties;
import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.config.SecurityConfig;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import com.enterprise.assistant.security.DatabaseUserDetailsService;
import com.enterprise.assistant.security.UserAccountRepository;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionOperations;

@WebMvcTest(ApprovalController.class)
@Import({SecurityConfig.class, DatabaseUserDetailsService.class})
class ApprovalListSecurityTest {
    @Autowired MockMvc mvc;
    @Autowired BCryptPasswordEncoder encoder;
    @MockitoBean ApprovalService approvalService;
    @MockitoBean UserAccountRepository accounts;
    @MockitoBean AuditLogRepository auditLogRepository;

    @Test
    void invalidStatusFilterReturnsBadRequest() throws Exception {
        var staff = new AssistantUserPrincipal(1L, "staff", encoder.encode("pw"), "SALES", 10, "STAFF");
        when(accounts.findByUsername("staff")).thenReturn(Optional.of(staff));

        mvc.perform(get("/api/approvals?status=BOGUS").with(httpBasic("staff", "pw")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        "Invalid approval status filter. Expected PENDING, APPROVED, or REJECTED."));
    }

    @Test
    void validListDelegatesToServiceWithParsedStatusAndLimit() throws Exception {
        var mgr = new AssistantUserPrincipal(2L, "mgr", encoder.encode("pw"), "SALES", 30, "MANAGER");
        when(accounts.findByUsername("mgr")).thenReturn(Optional.of(mgr));
        var item = new ApprovalListItemResponse(
                10L, 1L, "LEAVE_REQUEST", "{\"days\":1}", ApprovalStatus.PENDING,
                null, null, OffsetDateTime.now(), null, true);
        when(approvalService.listVisible(eq(ApprovalStatus.PENDING), eq(25), eq(mgr)))
                .thenReturn(List.of(item));

        mvc.perform(get("/api/approvals?status=pending&limit=25").with(httpBasic("mgr", "pw")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(10))
                .andExpect(jsonPath("$[0].canDecide").value(true));
    }

    @Test
    void listVisibleUsesSameScopeAndDecisionRulesAsService() {
        var repo = mock(ApprovalRepository.class);
        var executor = mock(ApprovalActionExecutor.class);
        var audit = mock(AuditLogRepository.class);
        var aiProps = new AiProperties("ollama", "http://localhost:11434/v1", "", "k", "", "qwen4", "bge-m3", 1024);
        var tx = TransactionOperations.withoutTransaction();
        var service = new ApprovalService(repo, executor, audit, aiProps, tx);

        var deptApprover = new AssistantUserPrincipal(20L, "lead", "h", "SALES", 20, "LEAD");
        var ownPending = new ApprovalRequest(1L, 20L, "LEAVE_REQUEST", "{}", ApprovalStatus.PENDING, null, null, OffsetDateTime.now(), null);
        var sameDeptPending = new ApprovalRequest(2L, 21L, "LEAVE_REQUEST", "{}", ApprovalStatus.PENDING, null, null, OffsetDateTime.now(), null);
        var otherDeptPending = new ApprovalRequest(3L, 99L, "LEAVE_REQUEST", "{}", ApprovalStatus.PENDING, null, null, OffsetDateTime.now(), null);
        var alreadyApproved = new ApprovalRequest(4L, 21L, "LEAVE_REQUEST", "{}", ApprovalStatus.APPROVED, 20L, "ok", OffsetDateTime.now(), OffsetDateTime.now());

        when(repo.findVisible(eq(20L), eq("SALES"), eq(false), eq(true), isNull(), anyInt()))
                .thenReturn(List.of(
                        new ApprovalRepository.VisibleApprovalRow(ownPending, "SALES"),
                        new ApprovalRepository.VisibleApprovalRow(sameDeptPending, "SALES"),
                        new ApprovalRepository.VisibleApprovalRow(otherDeptPending, "HR"),
                        new ApprovalRepository.VisibleApprovalRow(alreadyApproved, "SALES")));

        List<ApprovalListItemResponse> result = service.listVisible(null, 20, deptApprover);
        assertThat(result).hasSize(4);
        assertThat(result.get(0).canDecide()).isFalse(); // own request cannot be self-approved
        assertThat(result.get(1).canDecide()).isTrue();  // same dept PENDING
        assertThat(result.get(2).canDecide()).isFalse(); // other dept for level 20
        assertThat(result.get(3).canDecide()).isFalse(); // already APPROVED
        verify(repo).findVisible(20L, "SALES", false, true, null, 20);
        verify(repo, org.mockito.Mockito.never()).findRequesterDeptCode(org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void nonApproverWithDeptAllDoesNotReceiveExecutiveListScope() {
        var repo = mock(ApprovalRepository.class);
        var executor = mock(ApprovalActionExecutor.class);
        var audit = mock(AuditLogRepository.class);
        var aiProps = new AiProperties("ollama", "http://localhost:11434/v1", "", "k", "", "qwen4", "bge-m3", 1024);
        var tx = TransactionOperations.withoutTransaction();
        var service = new ApprovalService(repo, executor, audit, aiProps, tx);

        var staffAll = new AssistantUserPrincipal(50L, "staff_all", "h", "ALL", 10, "STAFF");
        when(repo.findVisible(eq(50L), eq("ALL"), eq(false), eq(false), isNull(), anyInt()))
                .thenReturn(List.of());

        service.listVisible(null, 20, staffAll);
        verify(repo).findVisible(50L, "ALL", false, false, null, 20);
    }
}
