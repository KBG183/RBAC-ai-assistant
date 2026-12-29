package com.enterprise.assistant.config;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import com.enterprise.assistant.security.AuthMeController;
import com.enterprise.assistant.security.DatabaseUserDetailsService;
import com.enterprise.assistant.security.UserAccountRepository;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest({AuthMeController.class, DevAccountController.class})
@Import({SecurityConfig.class, DatabaseUserDetailsService.class})
class StaticUiSecurityTest {
    @Autowired MockMvc mvc;
    @Autowired BCryptPasswordEncoder encoder;
    @MockitoBean UserAccountRepository accounts;
    @MockitoBean AuditLogRepository auditLogRepository;

    @Test
    void staticAssetsArePublicWithStrictCspAndNoAuditNoise() throws Exception {
        mvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Security-Policy", SecurityConfig.CONTENT_SECURITY_POLICY));
        mvc.perform(get("/app.js"))
                .andExpect(status().isOk());
        verifyNoInteractions(auditLogRepository);
    }

    @Test
    void authMeOmitsPasswordHashAndSetsNoStore() throws Exception {
        var user = new AssistantUserPrincipal(11L, "dev_sales_staff", encoder.encode("pw"), "SALES", 10, "STAFF");
        when(accounts.findByUsername("dev_sales_staff")).thenReturn(Optional.of(user));

        mvc.perform(get("/api/auth/me").with(httpBasic("dev_sales_staff", "pw")))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.username").value("dev_sales_staff"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
    }

    @Test
    void devAccountsEndpointIsDisabledOutsideDevProfile() throws Exception {
        var user = new AssistantUserPrincipal(11L, "dev_sales_staff", encoder.encode("pw"), "SALES", 10, "STAFF");
        when(accounts.findByUsername("dev_sales_staff")).thenReturn(Optional.of(user));

        mvc.perform(get("/api/dev/accounts").with(httpBasic("dev_sales_staff", "pw")))
                .andExpect(status().isNotFound());
    }

    @Test
    void crossOriginStateChangingApiRequestIsDenied() throws Exception {
        var user = new AssistantUserPrincipal(11L, "dev_sales_staff", encoder.encode("pw"), "SALES", 10, "STAFF");
        when(accounts.findByUsername("dev_sales_staff")).thenReturn(Optional.of(user));

        mvc.perform(post("/api/assistant/stream")
                        .with(httpBasic("dev_sales_staff", "pw"))
                        .header("Origin", "https://evil.example"))
                .andExpect(status().isForbidden());
    }
}
