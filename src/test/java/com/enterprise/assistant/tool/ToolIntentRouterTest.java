package com.enterprise.assistant.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.enterprise.assistant.ai.ChatClient;
import java.math.BigDecimal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ToolIntentRouterTest {
    @Mock ChatClient chatClient;
    ToolIntentRouter router;

    @BeforeEach
    void setUp() {
        router = new ToolIntentRouter(chatClient);
    }

    @Test
    void parsesAllFiveAllowedIntents() {
        ToolRouteDecision rag = router.parseDecision("{\"intent\":\"RAG_QUERY\",\"args\":{\"topK\":50}}");
        assertEquals(ToolIntent.RAG_QUERY, rag.intent());
        assertEquals(ToolIntentRouter.MAX_TOP_K, rag.arguments().get("topK"));

        ToolRouteDecision payrollGet = router.parseDecision("{\"intent\":\"PERSONAL_PAYROLL_GET\",\"args\":{\"payMonth\":\"2026-12\"}}");
        assertEquals(ToolIntent.PERSONAL_PAYROLL_GET, payrollGet.intent());
        assertEquals("2026-12", payrollGet.arguments().get("payMonth"));

        ToolRouteDecision payrollList = router.parseDecision("{\"intent\":\"PERSONAL_PAYROLL_LIST\",\"args\":{}}");
        assertEquals(ToolIntent.PERSONAL_PAYROLL_LIST, payrollList.intent());
        assertEquals(6, payrollList.arguments().get("limit"));

        ToolRouteDecision leaveBalance = router.parseDecision("{\"intent\":\"PERSONAL_LEAVE_BALANCE_GET\",\"args\":{\"leaveYear\":2026}}");
        assertEquals(ToolIntent.PERSONAL_LEAVE_BALANCE_GET, leaveBalance.intent());
        assertEquals(2026, leaveBalance.arguments().get("leaveYear"));

        ToolRouteDecision leaveReq = router.parseDecision("{\"intent\":\"HITL_LEAVE_REQUEST\",\"args\":{\"leaveYear\":2026,\"days\":1.5,\"reason\":\"Rest\"}}");
        assertEquals(ToolIntent.HITL_LEAVE_REQUEST, leaveReq.intent());
        assertEquals(new BigDecimal("1.50"), leaveReq.arguments().get("days"));
    }

    @Test
    void rejectsUnknownIntentMalformedJsonDuplicateKeysAndIdentitySpoofing() {
        assertThrows(InvalidToolDecisionException.class,
                () -> router.parseDecision("{\"intent\":\"DELETE_ALL\",\"args\":{}}"));
        assertThrows(InvalidToolDecisionException.class,
                () -> router.parseDecision("not-json"));
        assertThrows(InvalidToolDecisionException.class,
                () -> router.parseDecision("{\"intent\":\"RAG_QUERY\",\"intent\":\"RAG_QUERY\",\"args\":{}}"));
        assertThrows(InvalidToolDecisionException.class,
                () -> router.parseDecision("{\"intent\":\"PERSONAL_PAYROLL_GET\",\"args\":{\"payMonth\":\"2026-12\",\"userId\":99}}"));
        assertThrows(InvalidToolDecisionException.class,
                () -> router.parseDecision("{\"intent\":\"PERSONAL_PAYROLL_GET\",\"args\":{\"payMonth\":\"1999-12\"}}"));
    }

    @Test
    void delegatesSanitizedQueryToChatClientAndPropagatesExceptions() {
        when(chatClient.chat(anyString(), anyString()))
                .thenThrow(new RuntimeException("provider timeout"));

        assertThrows(RuntimeException.class, () -> router.route("What is my leave balance?"));
    }
}
