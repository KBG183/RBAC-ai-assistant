package com.enterprise.assistant.rag;

import com.enterprise.assistant.ai.AiProperties;
import com.enterprise.assistant.ai.ChatClient;
import com.enterprise.assistant.ai.EmbeddingClient;
import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.longThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RagQueryServiceTest {
    @Mock EmbeddingClient embeddings;
    @Mock ChatClient chat;
    @Mock RagChunkRepository repository;
    @Mock AuditLogRepository auditLogs;

    RagQueryService service;

    @BeforeEach
    void setUp() {
        var properties = new AiProperties(
                "openai-compatible", "http://localhost:11434/v1", "test-key", "policy-model", "bge-m3", 1024);
        service = new RagQueryService(embeddings, repository, chat, auditLogs, properties);
    }

    @Test
    void searchesUsingPrincipalAccessSkipsChatAndAuditsWhenNoChunksAreAuthorized() {
        var principal = new AssistantUserPrincipal(11L, "alice", "hash", "SALES", 10, "USER");
        var request = new RagQueryRequest("Where is the policy?", 3);
        float[] vector = {0.5f};
        when(embeddings.embed(request.query())).thenReturn(vector);
        when(repository.searchAuthorizedChunks(vector, "SALES", 10, 3)).thenReturn(List.of());

        RagQueryResponse response = service.query(request, principal);

        verify(repository).searchAuthorizedChunks(vector, "SALES", 10, 3);
        verifyNoInteractions(chat);
        assertEquals("No authorized sources are available to answer this question.", response.answer());
        assertTrue(response.citations().isEmpty());
        verifyAudit(principal, request, List.of(), response.answer());
    }

    @Test
    void sendsRetrievedContextToChatReturnsCitationsAndAudits() {
        var principal = new AssistantUserPrincipal(12L, "bob", "hash", "HR", 20, "MANAGER");
        var request = new RagQueryRequest("When is payroll?", 2);
        float[] vector = {0.25f};
        var first = new DocumentChunkSearchResult(31, 4, "Payroll Policy", 7, "Payroll runs on Friday.", 0.1);
        var second = new DocumentChunkSearchResult(45, 8, "Calendar", 2, "Holidays may shift payroll.", 0.2);
        when(embeddings.embed(request.query())).thenReturn(vector);
        when(repository.searchAuthorizedChunks(vector, "HR", 20, 2)).thenReturn(List.of(first, second));
        when(chat.chat(anyString(), anyString())).thenReturn("Usually Friday.");

        RagQueryResponse response = service.query(request, principal);

        var prompt = ArgumentCaptor.forClass(String.class);
        verify(chat).chat(anyString(), prompt.capture());
        assertTrue(prompt.getValue().contains(request.query()));
        assertTrue(prompt.getValue().contains(first.content()));
        assertTrue(prompt.getValue().contains(second.content()));
        assertEquals("Usually Friday.", response.answer());
        assertEquals(List.of(new RagQueryResponse.Citation("Payroll Policy", 7, 31),
                new RagQueryResponse.Citation("Calendar", 2, 45)), response.citations());
        verifyAudit(principal, request, List.of(31L, 45L), "Usually Friday.");
    }

    @Test
    void clampsTopKToMaximumAllowedBeforeQueryingRepository() {
        var principal = new AssistantUserPrincipal(13L, "carol", "hash", "ENG", 10, "USER");
        var request = new RagQueryRequest("Policy summary", 100);
        float[] vector = {0.1f};
        when(embeddings.embed(request.query())).thenReturn(vector);
        when(repository.searchAuthorizedChunks(vector, "ENG", 10, 20)).thenReturn(List.of());

        service.query(request, principal);

        verify(repository).searchAuthorizedChunks(vector, "ENG", 10, 20);
        verifyNoInteractions(chat);
        verifyAudit(principal, request, List.of(), "No authorized sources are available to answer this question.");
    }

    @Test
    void recordsAuditLogEvenWhenChatClientFails() {
        var principal = new AssistantUserPrincipal(15L, "dave", "hash", "FINANCE", 30, "ADMIN");
        var request = new RagQueryRequest("Budget summary?", 2);
        float[] vector = {0.3f};
        var chunk = new DocumentChunkSearchResult(77L, 9L, "Budget", 3, "Q4 budget details.", 0.05);
        when(embeddings.embed(request.query())).thenReturn(vector);
        when(repository.searchAuthorizedChunks(vector, "FINANCE", 30, 2)).thenReturn(List.of(chunk));
        when(chat.chat(anyString(), anyString())).thenThrow(new IllegalStateException("LLM timeout"));

        assertThrows(IllegalStateException.class, () -> service.query(request, principal));

        verifyAudit(principal, request, List.of(77L), "[ERROR] IllegalStateException");
    }

    @Test
    void rejectsPrincipalWithBlankDepartment() {
        var principal = new AssistantUserPrincipal(16L, "eve", "hash", " ", 10, "USER");
        var request = new RagQueryRequest("Policy?", 2);

        assertThrows(IllegalArgumentException.class, () -> service.query(request, principal));
        verifyNoInteractions(embeddings, repository, chat, auditLogs);
    }

    private void verifyAudit(
            AssistantUserPrincipal principal,
            RagQueryRequest request,
            List<Long> chunkIds,
            String answer) {
        verify(auditLogs).insert(
                eq(principal.userId()),
                eq(principal.username()),
                eq(principal.deptCode()),
                eq(principal.roleLevel()),
                eq(request.query()),
                eq(chunkIds),
                eq(answer),
                eq("openai-compatible"),
                eq("policy-model"),
                longThat(ms -> ms >= 0));
    }
}
