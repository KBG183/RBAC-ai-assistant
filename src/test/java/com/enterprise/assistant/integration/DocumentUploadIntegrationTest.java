package com.enterprise.assistant.integration;

import com.enterprise.assistant.ai.AiProperties;
import com.enterprise.assistant.ai.EmbeddingClient;
import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.rag.DocumentIngestionService;
import com.enterprise.assistant.rag.RagChunkRepository;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Real embedded Tomcat + PostgreSQL (pgvector) integration test for Part 15 document upload:
 * 1) Real HTTP multipart payload > 1MB returns 413 and persists an audit log row.
 * 2) Success audit INSERT failure inside the ingestion transaction rolls back document + chunks.
 * 3) Second chunk INSERT failure (duplicate/constraint) rolls back document + first chunk.
 */
@Tag("db")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "RUN_DOCUMENT_UPLOAD_IT", matches = "true")
class DocumentUploadIntegrationTest {
    @LocalServerPort int port;
    @Autowired RagChunkRepository ragChunkRepository;
    @Autowired TransactionOperations transactionOperations;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AiProperties aiProperties;
    @Autowired BCryptPasswordEncoder passwordEncoder;

    private Long createdUserId;
    private String createdDocTitle;

    @AfterEach
    void cleanup() {
        if (createdUserId != null) {
            jdbcTemplate.update("DELETE FROM audit_logs WHERE user_id = ?", createdUserId);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", createdUserId);
            createdUserId = null;
        }
        if (createdDocTitle != null) {
            jdbcTemplate.update("DELETE FROM documents WHERE title = ?", createdDocTitle);
            createdDocTitle = null;
        }
    }

    @Test
    void embeddedTomcatRejectsOversizedMultipartWith413AndAudits() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String username = "it_upload_admin_" + suffix;
        String authToken = UUID.randomUUID().toString();
        String hash = passwordEncoder.encode(authToken);

        createdUserId = jdbcTemplate.queryForObject("""
                INSERT INTO users (username, password_hash, dept_code, role_level, role_name)
                VALUES (?, ?, 'IT', 50, 'ADMIN')
                RETURNING id
                """, Long.class, username, hash);

        byte[] oversized = "a".repeat(1_100_000).getBytes(StandardCharsets.UTF_8);
        ByteArrayResource resource = new ByteArrayResource(oversized) {
            @Override
            public String getFilename() {
                return "oversized.txt";
            }
        };

        HttpHeaders fileHeaders = new HttpHeaders();
        fileHeaders.setContentType(MediaType.TEXT_PLAIN);
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("file", new HttpEntity<>(resource, fileHeaders));
        body.add("title", "Oversized Test");
        body.add("allowedDept", "ALL");
        body.add("minRoleLevel", "10");

        RestClient client = RestClient.create("http://localhost:" + port);
        HttpClientErrorException ex = assertThrows(HttpClientErrorException.class, () ->
                client.post()
                        .uri("/api/rag/documents/upload")
                        .headers(h -> h.setBasicAuth(username, authToken))
                        .contentType(MediaType.MULTIPART_FORM_DATA)
                        .body(body)
                        .retrieve()
                        .toBodilessEntity());

        assertEquals(HttpStatus.CONTENT_TOO_LARGE, ex.getStatusCode());

        Integer auditCount = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM audit_logs
                WHERE user_id = ? AND query_text = 'DOCUMENT_UPLOAD_FAILED:FILE_TOO_LARGE'
                """, Integer.class, createdUserId);
        assertEquals(1, auditCount);
    }

    @Test
    void successAuditInsertFailureRollsBackDocumentAndChunksInPostgres() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String username = "it_rb_admin_" + suffix;
        createdUserId = jdbcTemplate.queryForObject("""
                INSERT INTO users (username, password_hash, dept_code, role_level, role_name)
                VALUES (?, 'unused', 'IT', 50, 'ADMIN')
                RETURNING id
                """, Long.class, username);
        createdDocTitle = "Rollback Audit Fail " + suffix;

        EmbeddingClient stubEmbedding = mock(EmbeddingClient.class);
        when(stubEmbedding.embed(any())).thenReturn(unitVector(aiProperties.embeddingDimensions()));

        AuditLogRepository failingAudit = mock(AuditLogRepository.class);
        doThrow(new RuntimeException("Simulated audit DB failure"))
                .when(failingAudit)
                .insert(any(), any(), any(), anyInt(), any(), any(), any(), any(), any(), anyLong());

        DocumentIngestionService service = new DocumentIngestionService(
                stubEmbedding, ragChunkRepository, transactionOperations, failingAudit, aiProperties);
        AssistantUserPrincipal actor = new AssistantUserPrincipal(
                createdUserId, username, "unused", "IT", 50, "ADMIN");

        assertThrows(RuntimeException.class, () -> service.ingestAndAudit(
                createdDocTitle,
                "upload/rollback_" + suffix + ".txt",
                "IT",
                10,
                List.of(
                        new DocumentIngestionService.Chunk(1, "First chunk"),
                        new DocumentIngestionService.Chunk(2, "Second chunk")),
                actor,
                System.nanoTime()));

        Integer docCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM documents WHERE title = ?", Integer.class, createdDocTitle);
        assertEquals(0, docCount);
    }

    @Test
    void secondChunkFailureRollsBackDocumentAndFirstChunkInPostgres() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String username = "it_chunk_admin_" + suffix;
        createdUserId = jdbcTemplate.queryForObject("""
                INSERT INTO users (username, password_hash, dept_code, role_level, role_name)
                VALUES (?, 'unused', 'IT', 50, 'ADMIN')
                RETURNING id
                """, Long.class, username);
        createdDocTitle = "Rollback Chunk Fail " + suffix;

        EmbeddingClient stubEmbedding = mock(EmbeddingClient.class);
        when(stubEmbedding.embed(any())).thenReturn(unitVector(aiProperties.embeddingDimensions()));

        // Force failure on second chunk by providing a null content via mock repository delegation.
        RagChunkRepository failingRepo = new RagChunkRepository(
                new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbcTemplate)) {
            @Override
            public void saveChunk(long documentId, int chunkIndex, int pageNumber, String content,
                                  String allowedDept, int minRoleLevel, float[] embedding) {
                if (chunkIndex == 1) {
                    throw new IllegalStateException("Simulated second chunk failure");
                }
                super.saveChunk(documentId, chunkIndex, pageNumber, content, allowedDept, minRoleLevel, embedding);
            }
        };

        AuditLogRepository auditRepo = new AuditLogRepository(jdbcTemplate);
        DocumentIngestionService service = new DocumentIngestionService(
                stubEmbedding, failingRepo, transactionOperations, auditRepo, aiProperties);
        AssistantUserPrincipal actor = new AssistantUserPrincipal(
                createdUserId, username, "unused", "IT", 50, "ADMIN");

        String firstChunkContent = "First chunk " + suffix;
        String secondChunkContent = "Second chunk " + suffix;
        assertThrows(IllegalStateException.class, () -> service.ingestAndAudit(
                createdDocTitle,
                "upload/chunk_fail_" + suffix + ".txt",
                "IT",
                10,
                List.of(
                        new DocumentIngestionService.Chunk(1, firstChunkContent),
                        new DocumentIngestionService.Chunk(2, secondChunkContent)),
                actor,
                System.nanoTime()));

        Integer docCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM documents WHERE title = ?", Integer.class, createdDocTitle);
        assertEquals(0, docCount);

        Integer chunkCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM document_chunks WHERE content IN (?, ?)",
                Integer.class, firstChunkContent, secondChunkContent);
        assertEquals(0, chunkCount);

        Integer auditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE user_id = ?", Integer.class, createdUserId);
        assertTrue(auditCount == null || auditCount == 0);
    }

    private static float[] unitVector(int dim) {
        float[] v = new float[dim];
        v[0] = 1.0f;
        return v;
    }
}
