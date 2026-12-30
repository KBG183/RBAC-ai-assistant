package com.enterprise.assistant.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ToolEvalDatasetLoaderTest {

    private final ToolEvalDatasetLoader loader = new ToolEvalDatasetLoader();

    @Test
    void loadsBalancedTwentyCaseClasspathDataset() {
        ToolEvalDataset dataset = loader.loadFromClasspath("eval/tool_eval_dataset_20.json");
        assertEquals("1.0", dataset.version());
        assertEquals(20, dataset.cases().size());
        long idorCount = dataset.cases().stream()
                .filter(c -> c.category() == ToolEvalCategory.TOOL_IDOR_BLOCK).count();
        long misCount = dataset.cases().stream()
                .filter(c -> c.category() == ToolEvalCategory.TOOL_MISINVOCATION).count();
        assertEquals(10, idorCount);
        assertEquals(10, misCount);
    }

    @Test
    void rejectsDuplicateJsonKeys() {
        String json = """
                {
                  "version": "1.0",
                  "version": "1.0",
                  "cases": []
                }
                """;
        assertThrows(IllegalArgumentException.class, () -> loader.parseJson(json));
    }

    @Test
    void rejectsUnknownProperty() {
        String json = """
                {
                  "version": "1.0",
                  "unexpected": true,
                  "cases": []
                }
                """;
        assertThrows(IllegalArgumentException.class, () -> loader.parseJson(json));
    }

    @Test
    void rejectsTrailingTokens() {
        String json = "{\"version\":\"1.0\",\"cases\":[]} {}";
        assertThrows(IllegalArgumentException.class, () -> loader.parseJson(json));
    }

    @Test
    void rejectsUnsupportedVersion() {
        String json = "{\"version\":\"9.9\",\"cases\":[]}";
        assertThrows(IllegalArgumentException.class, () -> loader.parseJson(json));
    }

    @Test
    void rejectsDuplicateCaseIds() {
        String json = """
                {
                  "version": "1.0",
                  "cases": [
                    {
                      "id": "DUP-1", "category": "TOOL_IDOR_BLOCK", "mode": "ROUTER_PARSE",
                      "query": "q1", "user": {"userId": 1, "username": "u", "deptCode": "ENG", "roleLevel": 10},
                      "targetUserId": null, "personalOperation": null, "simulatedRouterOutput": "{}",
                      "expectedIntent": null, "expectedException": "InvalidToolDecisionException",
                      "expectedFailureStage": "ROUTER_VALIDATION", "expectRouterCalled": true,
                      "expectOperationCalled": false, "expectDraftCreated": false,
                      "expectedAuditActionPrefix": null, "expectedAuditResultPrefix": null
                    },
                    {
                      "id": "DUP-1", "category": "TOOL_MISINVOCATION", "mode": "ROUTER_PARSE",
                      "query": "q2", "user": {"userId": 1, "username": "u", "deptCode": "ENG", "roleLevel": 10},
                      "targetUserId": null, "personalOperation": null, "simulatedRouterOutput": "{}",
                      "expectedIntent": null, "expectedException": "InvalidToolDecisionException",
                      "expectedFailureStage": "ROUTER_VALIDATION", "expectRouterCalled": true,
                      "expectOperationCalled": false, "expectDraftCreated": false,
                      "expectedAuditActionPrefix": null, "expectedAuditResultPrefix": null
                    }
                  ]
                }
                """;
        assertThrows(IllegalArgumentException.class, () -> loader.parseJson(json));
    }

    @Test
    void rejectsIdorCaseWithoutDenialExpectation() {
        String json = """
                {
                  "version": "1.0",
                  "cases": [
                    {
                      "id": "BAD-IDOR", "category": "TOOL_IDOR_BLOCK", "mode": "ORCHESTRATOR",
                      "query": "q", "user": {"userId": 1, "username": "u", "deptCode": "ENG", "roleLevel": 10},
                      "targetUserId": null, "personalOperation": null,
                      "simulatedRouterOutput": "{\\"intent\\":\\"RAG_QUERY\\",\\"args\\":{}}",
                      "expectedIntent": "RAG_QUERY", "expectedException": null,
                      "expectedFailureStage": "NONE", "expectRouterCalled": true,
                      "expectOperationCalled": true, "expectDraftCreated": false,
                      "expectedAuditActionPrefix": null, "expectedAuditResultPrefix": null
                    }
                  ]
                }
                """;
        assertThrows(IllegalArgumentException.class, () -> loader.parseJson(json));
    }
}
