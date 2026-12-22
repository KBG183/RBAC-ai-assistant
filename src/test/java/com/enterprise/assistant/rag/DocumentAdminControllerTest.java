package com.enterprise.assistant.rag;

import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.config.SecurityConfig;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import com.enterprise.assistant.security.DatabaseUserDetailsService;
import com.enterprise.assistant.security.UserAccountRepository;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(DocumentAdminController.class)
@Import({SecurityConfig.class, DatabaseUserDetailsService.class})
class DocumentAdminControllerTest {
    @Autowired MockMvc mvc;
    @Autowired BCryptPasswordEncoder encoder;
    @MockitoBean DocumentUploadService uploadService;
    @MockitoBean DocumentUploadAuditService uploadAuditService;
    @MockitoBean UserAccountRepository accounts;
    @MockitoBean AuditLogRepository auditLogRepository;

    @Test
    void unauthenticatedUploadReturns401AndWritesAuditLog() throws Exception {
        var file = new MockMultipartFile("file", "policy.txt", "text/plain", "text".getBytes(StandardCharsets.UTF_8));

        mvc.perform(multipart("/api/rag/documents/upload")
                        .file(file)
                        .param("title", "Policy")
                        .param("allowedDept", "ALL")
                        .param("minRoleLevel", "10"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(uploadService);
        verify(auditLogRepository).insert(
                eq(null), eq("[ANONYMOUS]"), eq("[UNKNOWN]"), eq(0),
                eq("AUTH_REQUIRED:RAG_DOCUMENT_UPLOAD"), eq(List.of()),
                eq("[ERROR] Unauthorized"), eq("spring-security"), eq("none"), eq(0L));
    }

    @Test
    void nonAdminUploadReturns403AndWritesAccessDeniedAuditLog() throws Exception {
        var staff = new AssistantUserPrincipal(10L, "staff", encoder.encode("password"), "SALES", 10, "STAFF");
        when(accounts.findByUsername("staff")).thenReturn(Optional.of(staff));
        var file = new MockMultipartFile("file", "policy.txt", "text/plain", "text".getBytes(StandardCharsets.UTF_8));

        mvc.perform(multipart("/api/rag/documents/upload")
                        .file(file)
                        .param("title", "Policy")
                        .param("allowedDept", "ALL")
                        .param("minRoleLevel", "10")
                        .with(httpBasic("staff", "password")))
                .andExpect(status().isForbidden());

        verifyNoInteractions(uploadService);
        verify(auditLogRepository).insert(
                eq(10L), eq("staff"), eq("SALES"), eq(10),
                eq("ACCESS_DENIED:RAG_DOCUMENT_UPLOAD"), eq(List.of()),
                eq("[ERROR] Forbidden"), eq("spring-security"), eq("none"), eq(0L));
    }

    @Test
    void adminUploadReturns201WithMetadata() throws Exception {
        var admin = new AssistantUserPrincipal(1L, "admin", encoder.encode("password"), "IT", 50, "ADMIN");
        when(accounts.findByUsername("admin")).thenReturn(Optional.of(admin));
        var file = new MockMultipartFile("file", "policy.md", "text/markdown", "# Policy".getBytes(StandardCharsets.UTF_8));
        when(uploadService.upload(any(), eq("Policy"), eq("ALL"), eq(10), eq(admin)))
                .thenReturn(new DocumentUploadResponse(42L, "Policy", "upload/policy.md", "ALL", 10, 3));

        mvc.perform(multipart("/api/rag/documents/upload")
                        .file(file)
                        .param("title", "Policy")
                        .param("allowedDept", "ALL")
                        .param("minRoleLevel", "10")
                        .with(httpBasic("admin", "password")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.documentId").value(42))
                .andExpect(jsonPath("$.sourcePath").value("upload/policy.md"))
                .andExpect(jsonPath("$.chunkCount").value(3));
    }

    @Test
    void missingPartAndTypeMismatchReturn400WithFailureAudit() throws Exception {
        var admin = new AssistantUserPrincipal(1L, "admin", encoder.encode("password"), "IT", 50, "ADMIN");
        when(accounts.findByUsername("admin")).thenReturn(Optional.of(admin));

        mvc.perform(multipart("/api/rag/documents/upload")
                        .param("title", "Policy")
                        .param("allowedDept", "ALL")
                        .param("minRoleLevel", "10")
                        .with(httpBasic("admin", "password")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_PART"));

        var file = new MockMultipartFile("file", "policy.txt", "text/plain", "text".getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/api/rag/documents/upload")
                        .file(file)
                        .param("title", "Policy")
                        .param("allowedDept", "ALL")
                        .param("minRoleLevel", "not_a_number")
                        .with(httpBasic("admin", "password")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAM_TYPE"));

        verify(uploadAuditService).recordFailure(eq(admin), eq(DocumentUploadFailureCode.MISSING_PART), anyLong());
        verify(uploadAuditService).recordFailure(eq(admin), eq(DocumentUploadFailureCode.INVALID_PARAM_TYPE), anyLong());
    }

    @Test
    void uploadExceptionPropagatesStatusAndCode() throws Exception {
        var admin = new AssistantUserPrincipal(1L, "admin", encoder.encode("password"), "IT", 50, "ADMIN");
        when(accounts.findByUsername("admin")).thenReturn(Optional.of(admin));
        var file = new MockMultipartFile("file", "policy.txt", "text/plain", "text".getBytes(StandardCharsets.UTF_8));
        when(uploadService.upload(any(), eq("Policy"), eq("ALL"), eq(10), eq(admin)))
                .thenThrow(new DocumentUploadException(
                        HttpStatus.BAD_GATEWAY, DocumentUploadFailureCode.EMBEDDING_FAILED, "Embedding generation failed."));

        mvc.perform(multipart("/api/rag/documents/upload")
                        .file(file)
                        .param("title", "Policy")
                        .param("allowedDept", "ALL")
                        .param("minRoleLevel", "10")
                        .with(httpBasic("admin", "password")))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("EMBEDDING_FAILED"));
        verify(uploadAuditService).recordFailure(eq(admin), eq(DocumentUploadFailureCode.EMBEDDING_FAILED), anyLong());
    }

    @Test
    void uploadExceptionWithAuditedTrueSuppressesDuplicateAudit() throws Exception {
        var admin = new AssistantUserPrincipal(1L, "admin", encoder.encode("password"), "IT", 50, "ADMIN");
        when(accounts.findByUsername("admin")).thenReturn(Optional.of(admin));
        var file = new MockMultipartFile("file", "policy.txt", "text/plain", "text".getBytes(StandardCharsets.UTF_8));
        when(uploadService.upload(any(), eq("Policy"), eq("ALL"), eq(10), eq(admin)))
                .thenThrow(new DocumentUploadException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        DocumentUploadFailureCode.TOO_MANY_CONCURRENT_UPLOADS,
                        "Too many concurrent document uploads.",
                        null,
                        true));

        mvc.perform(multipart("/api/rag/documents/upload")
                        .file(file)
                        .param("title", "Policy")
                        .param("allowedDept", "ALL")
                        .param("minRoleLevel", "10")
                        .with(httpBasic("admin", "password")))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_CONCURRENT_UPLOADS"));

        verifyNoInteractions(uploadAuditService);
    }
}
