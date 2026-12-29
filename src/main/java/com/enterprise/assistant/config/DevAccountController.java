package com.enterprise.assistant.config;

import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Development-only demo account metadata endpoint.
 * Strictly requires 'dev' profile AND app.dev-ui.enabled=true AND authenticated principal.
 */
@RestController
@RequestMapping("/api/dev")
@Profile("dev")
@ConditionalOnProperty(name = "app.dev-ui.enabled", havingValue = "true", matchIfMissing = false)
public class DevAccountController {
    private static final List<DemoAccountSummary> DEMO_ACCOUNTS = List.of(
            new DemoAccountSummary("dev_sales_staff", "SALES", "STAFF"),
            new DemoAccountSummary("dev_sales_manager", "SALES", "MANAGER"),
            new DemoAccountSummary("dev_hr_manager", "HR", "MANAGER"),
            new DemoAccountSummary("dev_admin", "IT", "ADMIN"));

    @GetMapping("/accounts")
    public List<DemoAccountSummary> listDemoAccounts(
            @AuthenticationPrincipal AssistantUserPrincipal principal) {
        if (principal == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication is required.");
        }
        return DEMO_ACCOUNTS;
    }

    public record DemoAccountSummary(String username, String deptCode, String roleName) {}
}
