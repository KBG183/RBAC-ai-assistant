package com.enterprise.assistant.config;

import com.enterprise.assistant.audit.AuditLogRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Objects;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import com.enterprise.assistant.security.AssistantUserPrincipal;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {
    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            AuditLogRepository auditLogs) throws Exception {
        Objects.requireNonNull(auditLogs, "auditLogs is required");
        AuthenticationEntryPoint entryPoint = (request, response, authException) -> {
            String auditOperation = "AUTH_REQUIRED:" + resolveAuditOperation(request);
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

        AccessDeniedHandler accessDeniedHandler = (request, response, accessDeniedException) -> {
            String auditOperation = "ACCESS_DENIED:" + resolveAuditOperation(request);
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            Long userId = null;
            String username = "[ANONYMOUS]";
            String deptCode = "[UNKNOWN]";
            int roleLevel = 0;
            if (authentication != null && authentication.getPrincipal() instanceof AssistantUserPrincipal p) {
                userId = p.userId();
                username = p.username();
                deptCode = p.deptCode();
                roleLevel = p.roleLevel();
            }
            try {
                auditLogs.insert(
                        userId,
                        username,
                        deptCode,
                        roleLevel,
                        auditOperation,
                        List.of(),
                        "[ERROR] Forbidden",
                        "spring-security",
                        "none",
                        0L);
            } catch (RuntimeException ex) {
                response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Mandatory audit logging failed.");
                return;
            }
            response.sendError(HttpServletResponse.SC_FORBIDDEN, "Access is denied.");
        };

        return http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/api/rag/documents/upload").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .httpBasic(basic -> basic.authenticationEntryPoint(entryPoint))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .build();
    }

    private static String resolveAuditOperation(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) {
            return "OTHER";
        }
        String contextPath = request.getContextPath();
        String path = (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath))
                ? uri.substring(contextPath.length())
                : uri;
        if ("/api/rag/documents/upload".equals(path)) {
            return "RAG_DOCUMENT_UPLOAD";
        }
        if ("/api/personal/payrolls/recent".equals(path)) {
            return "PERSONAL_PAYROLL_LIST";
        }
        if (path.startsWith("/api/personal/payrolls/")) {
            return "PERSONAL_PAYROLL_GET";
        }
        if (path.startsWith("/api/personal/leave-balances/")) {
            return "PERSONAL_LEAVE_BALANCE_GET";
        }
        if ("/api/approvals".equals(path) || path.startsWith("/api/approvals/")) {
            return "APPROVALS";
        }
        if ("/api/rag".equals(path) || path.startsWith("/api/rag/")) {
            return "RAG";
        }
        if ("/api/assistant".equals(path) || path.startsWith("/api/assistant/")) {
            return "ASSISTANT";
        }
        return "OTHER";
    }

    @Bean
    BCryptPasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
