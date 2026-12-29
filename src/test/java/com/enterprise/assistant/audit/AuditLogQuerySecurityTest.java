package com.enterprise.assistant.audit;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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

@WebMvcTest(AuditLogController.class)
@Import({SecurityConfig.class, DatabaseUserDetailsService.class})
class AuditLogQuerySecurityTest {
    @Autowired MockMvc mvc;
    @Autowired BCryptPasswordEncoder encoder;
    @MockitoBean AuditLogRepository auditLogRepository;
    @MockitoBean UserAccountRepository accounts;

    @Test
    void nonAdminCannotSpoofUsernameOrDeptCodeAndReceivesRedactedSelfLogs() throws Exception {
        var staff = new AssistantUserPrincipal(15L, "dev_sales_staff", encoder.encode("pw"), "SALES", 10, "STAFF");
        when(accounts.findByUsername("dev_sales_staff")).thenReturn(Optional.of(staff));
        var raw = new AuditLogSummaryResponse(
                100L, 15L, "dev_sales_staff", "SALES", 10,
                "secret historical query", List.of(77L), "secret historical answer",
                "ollama", "qwen4", 120L, OffsetDateTime.now(), false);
        when(auditLogRepository.findByUserId(15L, 50)).thenReturn(List.of(raw));

        mvc.perform(get("/api/audit-logs?username=dev_admin&deptCode=IT")
                        .with(httpBasic("dev_sales_staff", "pw")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(100))
                .andExpect(jsonPath("$[0].queryText").value("[REDACTED]"))
                .andExpect(jsonPath("$[0].responseText").value("[REDACTED]"))
                .andExpect(jsonPath("$[0].referencedChunkIds").isEmpty())
                .andExpect(jsonPath("$[0].redacted").value(true));

        verify(auditLogRepository).findByUserId(15L, 50);
        verify(auditLogRepository, never()).findForAdmin(eq("dev_admin"), eq("IT"), anyInt());
    }

    @Test
    void adminReceivesFilteredUnredactedLogs() throws Exception {
        var admin = new AssistantUserPrincipal(1L, "dev_admin", encoder.encode("pw"), "IT", 50, "ADMIN");
        when(accounts.findByUsername("dev_admin")).thenReturn(Optional.of(admin));
        var raw = new AuditLogSummaryResponse(
                101L, 15L, "dev_sales_staff", "SALES", 10,
                "RAG_QUERY", List.of(42L), "ROUTED:RAG_QUERY",
                "ollama", "qwen4", 88L, OffsetDateTime.now(), false);
        when(auditLogRepository.findForAdmin("dev_sales_staff", "SALES", 25)).thenReturn(List.of(raw));

        mvc.perform(get("/api/audit-logs?username=dev_sales_staff&deptCode=SALES&limit=25")
                        .with(httpBasic("dev_admin", "pw")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].queryText").value("RAG_QUERY"))
                .andExpect(jsonPath("$[0].redacted").value(false));

        verify(auditLogRepository).findForAdmin("dev_sales_staff", "SALES", 25);
        verify(auditLogRepository, never()).findByUserId(anyLong(), anyInt());
    }

    @Test
    void excessiveLimitReturnsBadRequest() throws Exception {
        var admin = new AssistantUserPrincipal(1L, "dev_admin", encoder.encode("pw"), "IT", 50, "ADMIN");
        when(accounts.findByUsername("dev_admin")).thenReturn(Optional.of(admin));

        mvc.perform(get("/api/audit-logs?limit=999").with(httpBasic("dev_admin", "pw")))
                .andExpect(status().isBadRequest());
    }
}
