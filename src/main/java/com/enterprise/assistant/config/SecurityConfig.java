package com.enterprise.assistant.config;

import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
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
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {
    static final String[] PUBLIC_STATIC_PATHS = {
        "/", "/index.html", "/app.js", "/styles.css", "/favicon.ico"
    };
    private static final Set<String> PUBLIC_STATIC_SET = Set.of(PUBLIC_STATIC_PATHS);
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");
    static final String CONTENT_SECURITY_POLICY =
            "default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; "
                    + "img-src 'self' data:; object-src 'none'; base-uri 'none'; "
                    + "frame-ancestors 'none'; form-action 'self'";

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            AuditLogRepository auditLogs) throws Exception {
        Objects.requireNonNull(auditLogs, "auditLogs is required");
        AuthenticationEntryPoint entryPoint = (request, response, authException) -> {
            String path = extractPath(request);
            if (!isPublicStaticPath(path)) {
                String auditOperation = "AUTH_REQUIRED:" + resolveAuditOperation(path);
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
            }
            if (!isXmlHttpRequest(request)) {
                response.setHeader("WWW-Authenticate", "Basic realm=\"Realm\"");
            }
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Authentication is required.");
        };

        AccessDeniedHandler accessDeniedHandler = (request, response, accessDeniedException) -> {
            String path = extractPath(request);
            String auditOperation = "ACCESS_DENIED:" + resolveAuditOperation(path);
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

        OncePerRequestFilter apiSecurityHeaderAndOriginFilter = new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(
                    HttpServletRequest request,
                    HttpServletResponse response,
                    FilterChain filterChain) throws ServletException, IOException {
                String path = extractPath(request);
                if (path.startsWith("/api/")) {
                    response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
                    response.setHeader("Pragma", "no-cache");
                    String method = request.getMethod();
                    String origin = request.getHeader(HttpHeaders.ORIGIN);
                    if (origin != null && !origin.isBlank()
                            && method != null && !SAFE_METHODS.contains(method.toUpperCase())
                            && !isSameOrigin(origin, request)) {
                        response.sendError(HttpServletResponse.SC_FORBIDDEN, "Cross-origin state-changing request denied.");
                        return;
                    }
                }
                filterChain.doFilter(request, response);
            }
        };

        return http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives(CONTENT_SECURITY_POLICY))
                        .referrerPolicy(ref -> ref.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER)))
                .addFilterBefore(apiSecurityHeaderAndOriginFilter, AuthorizationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, PUBLIC_STATIC_PATHS).permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/rag/documents/upload").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .httpBasic(basic -> basic.authenticationEntryPoint(entryPoint))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .build();
    }

    private static boolean isPublicStaticPath(String path) {
        return PUBLIC_STATIC_SET.contains(path);
    }

    private static boolean isXmlHttpRequest(HttpServletRequest request) {
        return "XMLHttpRequest".equalsIgnoreCase(request.getHeader("X-Requested-With"));
    }

    private static boolean isSameOrigin(String originHeader, HttpServletRequest request) {
        try {
            URI origin = URI.create(originHeader.trim());
            if (origin.getScheme() == null || origin.getHost() == null) {
                return false;
            }
            String reqScheme = request.getScheme();
            String reqHost = request.getServerName();
            int reqPort = effectivePort(reqScheme, request.getServerPort());
            int originPort = effectivePort(origin.getScheme(), origin.getPort());
            return reqScheme.equalsIgnoreCase(origin.getScheme())
                    && reqHost.equalsIgnoreCase(origin.getHost())
                    && reqPort == originPort;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static int effectivePort(String scheme, int port) {
        if (port > 0) {
            return port;
        }
        return "https".equalsIgnoreCase(scheme) ? 443 : 80;
    }

    private static String extractPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) {
            return "";
        }
        String contextPath = request.getContextPath();
        return (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath))
                ? uri.substring(contextPath.length())
                : uri;
    }

    private static String resolveAuditOperation(String path) {
        if (path == null || path.isEmpty() || isPublicStaticPath(path)) {
            return "OTHER";
        }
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
        if ("/api/assistant/stream".equals(path)) {
            return "ASSISTANT_STREAM";
        }
        if ("/api/assistant".equals(path) || path.startsWith("/api/assistant/")) {
            return "ASSISTANT";
        }
        if ("/api/audit-logs".equals(path) || path.startsWith("/api/audit-logs/")) {
            return "AUDIT_LOGS";
        }
        if ("/api/auth/me".equals(path)) {
            return "AUTH_ME";
        }
        if (path.startsWith("/api/dev/")) {
            return "DEV_UI";
        }
        return "OTHER";
    }

    @Bean
    BCryptPasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
