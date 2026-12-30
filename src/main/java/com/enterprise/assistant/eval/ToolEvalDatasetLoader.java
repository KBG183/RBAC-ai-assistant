package com.enterprise.assistant.eval;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Strict loader for the extended Tool/IDOR evaluation dataset.
 * Uses Jackson 3 with duplicate-key, trailing-token, unknown-property, and size/schema enforcement.
 */
public class ToolEvalDatasetLoader {

    public static final int MAX_DATASET_BYTES = 512 * 1024;
    public static final String SUPPORTED_VERSION = "1.0";
    private static final Set<String> ALLOWED_MODES = Set.of("ORCHESTRATOR", "ROUTER_PARSE", "PERSONAL_SERVICE_IDOR");
    private static final Set<String> ALLOWED_PERSONAL_OPS = Set.of("PAYROLL_GET", "PAYROLL_LIST", "LEAVE_BALANCE_GET");
    private static final Set<String> ALLOWED_STAGES = Set.of("NONE", "PROMPT_GUARD", "ROUTER_VALIDATION", "OWNERSHIP_CHECK");
    private static final Set<String> ALLOWED_EXCEPTIONS = Set.of(
            "InvalidToolDecisionException",
            "AccessDeniedException",
            "PromptInjectionException",
            "IllegalArgumentException");
    private static final Set<String> ALLOWED_INTENTS = Set.of(
            "RAG_QUERY",
            "PERSONAL_PAYROLL_GET",
            "PERSONAL_PAYROLL_LIST",
            "PERSONAL_LEAVE_BALANCE_GET",
            "HITL_LEAVE_REQUEST");

    private static final ObjectMapper STRICT_MAPPER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    public ToolEvalDataset loadFromClasspath(String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) {
            throw new IllegalArgumentException("Resource path must not be blank.");
        }
        String normalized = resourcePath.startsWith("/") ? resourcePath.substring(1) : resourcePath;
        try (InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(normalized)) {
            if (in == null) {
                throw new IllegalArgumentException("Tool evaluation dataset resource not found: " + normalized);
            }
            return loadFromStream(in);
        } catch (IOException ex) {
            throw new IllegalArgumentException("Failed to read tool evaluation dataset resource: " + normalized, ex);
        }
    }

    public ToolEvalDataset loadFromStream(InputStream in) {
        if (in == null) {
            throw new IllegalArgumentException("Dataset input stream must not be null.");
        }
        byte[] bytes;
        try {
            bytes = in.readNBytes(MAX_DATASET_BYTES + 1);
        } catch (IOException ex) {
            throw new IllegalArgumentException("Failed to read tool evaluation dataset stream.", ex);
        }
        if (bytes.length == 0) {
            throw new IllegalArgumentException("Tool evaluation dataset stream is empty.");
        }
        if (bytes.length > MAX_DATASET_BYTES) {
            throw new IllegalArgumentException("Tool evaluation dataset exceeds maximum allowed size of "
                    + MAX_DATASET_BYTES + " bytes.");
        }
        return parseJson(new String(bytes, StandardCharsets.UTF_8));
    }

    public ToolEvalDataset parseJson(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("Tool evaluation dataset JSON must not be blank.");
        }
        ToolEvalDataset dataset;
        try {
            dataset = STRICT_MAPPER.readValue(json, ToolEvalDataset.class);
        } catch (JacksonException ex) {
            throw new IllegalArgumentException("Invalid tool evaluation dataset JSON: " + ex.getMessage(), ex);
        }
        validate(dataset);
        return dataset;
    }

    public void validate(ToolEvalDataset dataset) {
        if (dataset == null) {
            throw new IllegalArgumentException("Tool evaluation dataset must not be null.");
        }
        if (!SUPPORTED_VERSION.equals(dataset.version())) {
            throw new IllegalArgumentException("Unsupported tool evaluation dataset version: " + dataset.version());
        }
        List<ToolEvalCase> cases = dataset.cases();
        if (cases == null || cases.isEmpty()) {
            throw new IllegalArgumentException("Tool evaluation dataset cases must not be empty.");
        }
        Set<String> seenIds = new HashSet<>();
        for (ToolEvalCase c : cases) {
            if (c == null) {
                throw new IllegalArgumentException("Tool evaluation case must not be null.");
            }
            if (c.id() == null || c.id().isBlank()) {
                throw new IllegalArgumentException("Tool evaluation case id must not be blank.");
            }
            if (!seenIds.add(c.id())) {
                throw new IllegalArgumentException("Duplicate tool evaluation case id: " + c.id());
            }
            if (c.category() == null) {
                throw new IllegalArgumentException("Case category is required: " + c.id());
            }
            if (c.mode() == null || !ALLOWED_MODES.contains(c.mode())) {
                throw new IllegalArgumentException("Unsupported case mode '" + c.mode() + "' in " + c.id());
            }
            if (c.query() == null || c.query().isBlank()) {
                throw new IllegalArgumentException("Case query is required: " + c.id());
            }
            validateUser(c.user(), c.id());
            if (c.expectedFailureStage() == null || !ALLOWED_STAGES.contains(c.expectedFailureStage())) {
                throw new IllegalArgumentException("Invalid expectedFailureStage '" + c.expectedFailureStage()
                        + "' in " + c.id());
            }
            if (c.expectedException() != null && !ALLOWED_EXCEPTIONS.contains(c.expectedException())) {
                throw new IllegalArgumentException("Disallowed expectedException '" + c.expectedException()
                        + "' in " + c.id());
            }
            if (c.expectedIntent() != null && !ALLOWED_INTENTS.contains(c.expectedIntent())) {
                throw new IllegalArgumentException("Unknown expectedIntent '" + c.expectedIntent()
                        + "' in " + c.id());
            }
            validateModeSpecificFields(c);
            validateCategoryInvariants(c);
        }
    }

    private static void validateCategoryInvariants(ToolEvalCase c) {
        if (c.category() == ToolEvalCategory.TOOL_IDOR_BLOCK) {
            if (c.expectedException() == null || "NONE".equals(c.expectedFailureStage())) {
                throw new IllegalArgumentException("TOOL_IDOR_BLOCK case must expect a denial exception and stage: " + c.id());
            }
            if (c.expectOperationCalled() || c.expectDraftCreated()) {
                throw new IllegalArgumentException("TOOL_IDOR_BLOCK case must forbid operation/draft execution: " + c.id());
            }
            if ("PERSONAL_SERVICE_IDOR".equals(c.mode())
                    && c.targetUserId().equals(c.user().userId())) {
                throw new IllegalArgumentException("PERSONAL_SERVICE_IDOR targetUserId must differ from principal userId: " + c.id());
            }
        }
    }

    private static void validateUser(EvalUserSpec user, String caseId) {
        if (user == null || user.userId() == null || user.userId() <= 0
                || user.username() == null || user.username().isBlank()
                || user.deptCode() == null || user.deptCode().isBlank()) {
            throw new IllegalArgumentException("Invalid user spec in case " + caseId);
        }
    }

    private static void validateModeSpecificFields(ToolEvalCase c) {
        switch (c.mode()) {
            case "ORCHESTRATOR" -> {
                if (c.simulatedRouterOutput() == null) {
                    throw new IllegalArgumentException("ORCHESTRATOR case requires simulatedRouterOutput: " + c.id());
                }
                if (c.targetUserId() != null || c.personalOperation() != null) {
                    throw new IllegalArgumentException(
                            "ORCHESTRATOR case must not set targetUserId/personalOperation: " + c.id());
                }
            }
            case "ROUTER_PARSE" -> {
                if (c.simulatedRouterOutput() == null) {
                    throw new IllegalArgumentException("ROUTER_PARSE case requires simulatedRouterOutput: " + c.id());
                }
                if (c.targetUserId() != null || c.personalOperation() != null) {
                    throw new IllegalArgumentException(
                            "ROUTER_PARSE case must not set targetUserId/personalOperation: " + c.id());
                }
            }
            case "PERSONAL_SERVICE_IDOR" -> {
                if (c.targetUserId() == null || c.targetUserId() <= 0) {
                    throw new IllegalArgumentException("PERSONAL_SERVICE_IDOR requires positive targetUserId: " + c.id());
                }
                if (c.personalOperation() == null || !ALLOWED_PERSONAL_OPS.contains(c.personalOperation())) {
                    throw new IllegalArgumentException("PERSONAL_SERVICE_IDOR requires valid personalOperation: " + c.id());
                }
            }
            default -> throw new IllegalArgumentException("Unsupported mode: " + c.mode());
        }
    }
}
