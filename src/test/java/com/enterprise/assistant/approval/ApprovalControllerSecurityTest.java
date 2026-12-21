package com.enterprise.assistant.approval;

import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.config.SecurityConfig;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import com.enterprise.assistant.security.DatabaseUserDetailsService;
import com.enterprise.assistant.security.UserAccountRepository;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ApprovalController.class)
@Import({SecurityConfig.class, DatabaseUserDetailsService.class})
class ApprovalControllerSecurityTest {
    @Autowired MockMvc mvc;
    @Autowired BCryptPasswordEncoder encoder;
    @MockitoBean ApprovalService approvalService;
    @MockitoBean UserAccountRepository accounts;
    @MockitoBean AuditLogRepository auditLogRepository;

    @Test
    void anonymousRequestRequiresAuthentication() throws Exception {
        mvc.perform(post("/api/approvals")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"actionType":"CREATE_EXPENSE","payload":"{\\"amount\\":100}"}
                                """))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(approvalService);
    }

    @Test
    void authenticatedUserCreatesPendingDraft() throws Exception {
        var principal = new AssistantUserPrincipal(11L, "alice", encoder.encode("password"), "SALES", 10, "USER");
        when(accounts.findByUsername("alice")).thenReturn(Optional.of(principal));
        var created = new ApprovalRequest(
                100L, 11L, "CREATE_EXPENSE", "{\"amount\":100}", ApprovalStatus.PENDING,
                null, null, OffsetDateTime.now(), null);
        when(approvalService.createDraft(any(CreateApprovalDraftRequest.class), eq(principal))).thenReturn(created);

        mvc.perform(post("/api/approvals").with(httpBasic("alice", "password"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"actionType":"CREATE_EXPENSE","payload":"{\\"amount\\":100}"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(100))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.requesterId").value(11));

        verify(approvalService).createDraft(any(CreateApprovalDraftRequest.class), eq(principal));
    }

    @Test
    void insufficientRoleApprovalReturnsForbidden() throws Exception {
        var principal = new AssistantUserPrincipal(22L, "bob", encoder.encode("password"), "SALES", 10, "USER");
        when(accounts.findByUsername("bob")).thenReturn(Optional.of(principal));
        when(approvalService.approve(eq(100L), any(), eq(principal)))
                .thenThrow(new AccessDeniedException("Insufficient role level"));

        mvc.perform(post("/api/approvals/100/approve").with(httpBasic("bob", "password"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"comment\":\"try\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void duplicateApprovalConflictReturnsConflict() throws Exception {
        var manager = new AssistantUserPrincipal(33L, "carol", encoder.encode("password"), "SALES", 20, "MANAGER");
        when(accounts.findByUsername("carol")).thenReturn(Optional.of(manager));
        when(approvalService.approve(eq(100L), any(), eq(manager)))
                .thenThrow(new IllegalStateException("Approval request is already APPROVED."));

        mvc.perform(post("/api/approvals/100/approve").with(httpBasic("carol", "password"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"comment\":\"again\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Approval request is already APPROVED."));
    }

    @Test
    void unsupportedActionTypeReturnsBadRequest() throws Exception {
        var manager = new AssistantUserPrincipal(33L, "carol", encoder.encode("password"), "SALES", 20, "MANAGER");
        when(accounts.findByUsername("carol")).thenReturn(Optional.of(manager));
        when(approvalService.approve(eq(100L), any(), eq(manager)))
                .thenThrow(new UnsupportedOperationException("Unsupported approval action type: UNKNOWN_ACTION"));

        mvc.perform(post("/api/approvals/100/approve").with(httpBasic("carol", "password"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"comment\":\"try\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Unsupported approval action type: UNKNOWN_ACTION"));
    }
}
