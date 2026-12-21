package com.enterprise.assistant.config;

import com.enterprise.assistant.audit.AuditLogRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Objects;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {
    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            AuditLogRepository auditLogs) throws Exception {
        Objects.requireNonNull(auditLogs, "auditLogs is required");
        AuthenticationEntryPoint entryPoint = (request, response, authException) -> {
            String auditOperation = resolveAuditOperation(request);
            try {
                auditLogs.insert(
                        null,
                        "[ANONYMOUS]",
                        "[UNKNOWN]",
                        0,
                        auditOperation,
                        List.of(),
                        "[ERROR] Unauthorized",
                        "spring-security",
                        "none",
                        0L);
            } catch (RuntimeException ex) {
                response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Mandatory audit logging failed.");
                return;
            }
            response.setHeader("WWW-Authenticate", "Basic realm=\"Realm\"");
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Authentication is required.");
        };

        return http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                .httpBasic(basic -> basic.authenticationEntryPoint(entryPoint))
                .exceptionHandling(ex -> ex.authenticationEntryPoint(entryPoint))
                .build();
    }

    private static String resolveAuditOperation(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) {
            return "AUTH_REQUIRED:OTHER";
        }
        String contextPath = request.getContextPath();
        String path = (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath))
                ? uri.substring(contextPath.length())
                : uri;
        if ("/api/personal/payrolls/recent".equals(path)) {
            return "AUTH_REQUIRED:PERSONAL_PAYROLL_LIST";
        }
        if (path.startsWith("/api/personal/payrolls/")) {
            return "AUTH_REQUIRED:PERSONAL_PAYROLL_GET";
        }
        if (path.startsWith("/api/personal/leave-balances/")) {
            return "AUTH_REQUIRED:PERSONAL_LEAVE_BALANCE_GET";
        }
        if ("/api/approvals".equals(path) || path.startsWith("/api/approvals/")) {
            return "AUTH_REQUIRED:APPROVALS";
        }
        if ("/api/rag".equals(path) || path.startsWith("/api/rag/")) {
            return "AUTH_REQUIRED:RAG";
        }
        if ("/api/assistant".equals(path) || path.startsWith("/api/assistant/")) {
            return "AUTH_REQUIRED:ASSISTANT";
        }
        return "AUTH_REQUIRED:OTHER";
    }

    @Bean
    BCryptPasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
