package com.enterprise.assistant.tool;

import com.enterprise.assistant.ai.ChatClient;
import com.enterprise.assistant.approval.LeaveRequestPayload;
import com.enterprise.assistant.approval.LeaveRequestPayloadValidator;
import com.enterprise.assistant.personal.PersonalWorkService;
import java.math.BigDecimal;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Classifies a sanitized user query into an allow-listed {@link ToolIntent} using {@link ChatClient}.
 * Uses strict deny-by-default JSON parsing and rejects any unknown or identity-bearing keys.
 */
@Component
public class ToolIntentRouter {
    public static final int DEFAULT_TOP_K = 5;
    public static final int MIN_TOP_K = 1;
    public static final int MAX_TOP_K = 20;
    public static final int MAX_RESPONSE_CHARS = 4096;

    private static final Pattern PAY_MONTH_PATTERN = Pattern.compile("^(20\\d{2}|2100)-(0[1-9]|1[0-2])$");
    private static final Set<String> TOP_LEVEL_KEYS = Set.of("intent", "args");
    private static final Set<String> RAG_KEYS = Set.of("topK");
    private static final Set<String> PAYROLL_GET_KEYS = Set.of("payMonth");
    private static final Set<String> PAYROLL_LIST_KEYS = Set.of("limit");
    private static final Set<String> LEAVE_BALANCE_KEYS = Set.of("leaveYear");
    private static final Set<String> LEAVE_REQUEST_KEYS = Set.of("leaveYear", "days", "reason");

    private static final String ROUTER_SYSTEM_PROMPT = """
            You are a strict enterprise intent router. Return ONLY one JSON object with keys "intent" and "args".
            Allowed intents and exact allowed arg keys:
            - "RAG_QUERY": {"topK": integer 1..20 (optional)} for company policies, guides, and informational questions.
            - "PERSONAL_PAYROLL_GET": {"payMonth": "YYYY-MM" (year 2000..2100)} for a specific month's own payroll.
            - "PERSONAL_PAYROLL_LIST": {"limit": integer 1..24 (optional)} for recent own payroll records.
            - "PERSONAL_LEAVE_BALANCE_GET": {"leaveYear": integer 2000..2100} for own annual leave balance.
            - "HITL_LEAVE_REQUEST": {"leaveYear": integer 2000..2100, "days": positive number <= 365 (max 2 decimals), "reason": optional string} ONLY when the user explicitly requests to submit/apply for annual leave.
            Never classify informational or hypothetical leave questions as HITL_LEAVE_REQUEST.
            Never include userId, deptCode, roleLevel, requesterId, or any other keys.
            """;

    private static final ObjectMapper STRICT_MAPPER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private final ChatClient chatClient;

    public ToolIntentRouter(ChatClient chatClient) {
        this.chatClient = Objects.requireNonNull(chatClient, "chatClient is required");
    }

    public ToolRouteDecision route(String sanitizedQuery) {
        if (sanitizedQuery == null || sanitizedQuery.isBlank()) {
            throw new IllegalArgumentException("Sanitized query is required.");
        }
        String raw = chatClient.chat(ROUTER_SYSTEM_PROMPT, sanitizedQuery);
        return parseDecision(raw);
    }

    public ToolRouteDecision parseDecision(String rawOutput) {
        if (rawOutput == null || rawOutput.isBlank()) {
            throw new InvalidToolDecisionException("Router returned empty output.");
        }
        String trimmed = rawOutput.trim();
        if (trimmed.length() > MAX_RESPONSE_CHARS) {
            throw new InvalidToolDecisionException("Router output exceeds maximum allowed length.");
        }
        JsonNode root;
        try {
            root = STRICT_MAPPER.readTree(trimmed);
        } catch (JacksonException ex) {
            throw new InvalidToolDecisionException("Router output must be a strict JSON object.", ex);
        }
        if (root == null || !root.isObject()) {
            throw new InvalidToolDecisionException("Router output must be a JSON object.");
        }
        assertAllowedKeys(root, TOP_LEVEL_KEYS, "top-level");

        JsonNode intentNode = root.get("intent");
        if (intentNode == null || !intentNode.isString()) {
            throw new InvalidToolDecisionException("Router output must contain string field 'intent'.");
        }
        ToolIntent intent;
        try {
            intent = ToolIntent.valueOf(intentNode.asString().trim());
        } catch (IllegalArgumentException ex) {
            throw new InvalidToolDecisionException("Unknown tool intent: " + intentNode.asString(), ex);
        }

        JsonNode argsNode = root.get("args");
        if (argsNode == null || argsNode.isNull()) {
            argsNode = STRICT_MAPPER.createObjectNode();
        }
        if (!argsNode.isObject()) {
            throw new InvalidToolDecisionException("Router field 'args' must be a JSON object.");
        }

        return switch (intent) {
            case RAG_QUERY -> parseRagArgs(argsNode);
            case PERSONAL_PAYROLL_GET -> parsePayrollGetArgs(argsNode);
            case PERSONAL_PAYROLL_LIST -> parsePayrollListArgs(argsNode);
            case PERSONAL_LEAVE_BALANCE_GET -> parseLeaveBalanceArgs(argsNode);
            case HITL_LEAVE_REQUEST -> parseLeaveRequestArgs(argsNode);
        };
    }

    private static ToolRouteDecision parseRagArgs(JsonNode args) {
        assertAllowedKeys(args, RAG_KEYS, "RAG_QUERY");
        int topK = DEFAULT_TOP_K;
        JsonNode topKNode = args.get("topK");
        if (topKNode != null && !topKNode.isNull()) {
            if (!topKNode.isIntegralNumber() || !topKNode.canConvertToInt()) {
                throw new InvalidToolDecisionException("topK must be an integer.");
            }
            topK = Math.max(MIN_TOP_K, Math.min(topKNode.asInt(), MAX_TOP_K));
        }
        return new ToolRouteDecision(ToolIntent.RAG_QUERY, Map.of("topK", topK));
    }

    private static ToolRouteDecision parsePayrollGetArgs(JsonNode args) {
        assertAllowedKeys(args, PAYROLL_GET_KEYS, "PERSONAL_PAYROLL_GET");
        JsonNode monthNode = args.get("payMonth");
        if (monthNode == null || !monthNode.isString()) {
            throw new InvalidToolDecisionException("payMonth string is required.");
        }
        String payMonth = monthNode.asString().trim();
        if (!PAY_MONTH_PATTERN.matcher(payMonth).matches()) {
            throw new InvalidToolDecisionException("payMonth must match YYYY-MM with year 2000..2100.");
        }
        return new ToolRouteDecision(ToolIntent.PERSONAL_PAYROLL_GET, Map.of("payMonth", payMonth));
    }

    private static ToolRouteDecision parsePayrollListArgs(JsonNode args) {
        assertAllowedKeys(args, PAYROLL_LIST_KEYS, "PERSONAL_PAYROLL_LIST");
        int limit = PersonalWorkService.DEFAULT_PAYROLL_LIMIT;
        JsonNode limitNode = args.get("limit");
        if (limitNode != null && !limitNode.isNull()) {
            if (!limitNode.isIntegralNumber() || !limitNode.canConvertToInt()) {
                throw new InvalidToolDecisionException("limit must be an integer.");
            }
            limit = limitNode.asInt();
            if (limit < 1 || limit > PersonalWorkService.MAX_PAYROLL_LIMIT) {
                throw new InvalidToolDecisionException("limit must be between 1 and " + PersonalWorkService.MAX_PAYROLL_LIMIT + ".");
            }
        }
        return new ToolRouteDecision(ToolIntent.PERSONAL_PAYROLL_LIST, Map.of("limit", limit));
    }

    private static ToolRouteDecision parseLeaveBalanceArgs(JsonNode args) {
        assertAllowedKeys(args, LEAVE_BALANCE_KEYS, "PERSONAL_LEAVE_BALANCE_GET");
        JsonNode yearNode = args.get("leaveYear");
        if (yearNode == null || !yearNode.isIntegralNumber() || !yearNode.canConvertToInt()) {
            throw new InvalidToolDecisionException("leaveYear integer is required.");
        }
        int leaveYear = yearNode.asInt();
        if (leaveYear < LeaveRequestPayloadValidator.MIN_YEAR || leaveYear > LeaveRequestPayloadValidator.MAX_YEAR) {
            throw new InvalidToolDecisionException("leaveYear must be between 2000 and 2100.");
        }
        return new ToolRouteDecision(ToolIntent.PERSONAL_LEAVE_BALANCE_GET, Map.of("leaveYear", leaveYear));
    }

    private static ToolRouteDecision parseLeaveRequestArgs(JsonNode args) {
        assertAllowedKeys(args, LEAVE_REQUEST_KEYS, "HITL_LEAVE_REQUEST");
        try {
            LeaveRequestPayload payload = LeaveRequestPayloadValidator.parseAndValidate(STRICT_MAPPER.writeValueAsString(args));
            BigDecimal days = payload.days();
            String reason = payload.reason() == null ? "" : payload.reason();
            return new ToolRouteDecision(
                    ToolIntent.HITL_LEAVE_REQUEST,
                    Map.of(
                            "leaveYear", payload.leaveYear(),
                            "days", days,
                            "reason", reason));
        } catch (IllegalArgumentException | JacksonException ex) {
            throw new InvalidToolDecisionException("Invalid LEAVE_REQUEST arguments.", ex);
        }
    }

    private static void assertAllowedKeys(JsonNode objectNode, Set<String> allowedKeys, String context) {
        Iterator<String> names = objectNode.propertyNames().iterator();
        while (names.hasNext()) {
            String key = names.next();
            if (!allowedKeys.contains(key)) {
                throw new InvalidToolDecisionException("Disallowed key in " + context + ": " + key);
            }
        }
    }
}
