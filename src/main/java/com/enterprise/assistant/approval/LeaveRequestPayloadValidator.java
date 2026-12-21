package com.enterprise.assistant.approval;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Iterator;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Strict, deny-by-default validator for {@code LEAVE_REQUEST} approval payloads.
 * Shared across AI tool routing, direct draft creation, and post-approval execution.
 */
public final class LeaveRequestPayloadValidator {
    public static final String ACTION_TYPE = "LEAVE_REQUEST";
    public static final int MIN_YEAR = 2000;
    public static final int MAX_YEAR = 2100;
    public static final BigDecimal MAX_DAYS = new BigDecimal("365.00");
    public static final int MAX_REASON_LENGTH = 500;
    public static final int MAX_PAYLOAD_LENGTH = 4096;

    private static final Set<String> ALLOWED_KEYS = Set.of("leaveYear", "days", "reason");
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\x00-\\x1F\\x7F]");
    private static final ObjectMapper STRICT_MAPPER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private LeaveRequestPayloadValidator() {}

    public static LeaveRequestPayload parseAndValidate(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) {
            throw new IllegalArgumentException("LEAVE_REQUEST payload is required.");
        }
        String trimmed = payloadJson.trim();
        if (trimmed.length() > MAX_PAYLOAD_LENGTH) {
            throw new IllegalArgumentException("LEAVE_REQUEST payload exceeds maximum allowed length.");
        }
        JsonNode root;
        try {
            root = STRICT_MAPPER.readTree(trimmed);
        } catch (JacksonException ex) {
            throw new IllegalArgumentException("LEAVE_REQUEST payload must be a strict JSON object without duplicates or trailing tokens.", ex);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("LEAVE_REQUEST payload must be a JSON object.");
        }

        Iterator<String> names = root.propertyNames().iterator();
        while (names.hasNext()) {
            String key = names.next();
            if (!ALLOWED_KEYS.contains(key)) {
                throw new IllegalArgumentException("Disallowed field in LEAVE_REQUEST payload: " + key);
            }
        }

        JsonNode yearNode = root.get("leaveYear");
        if (yearNode == null || !yearNode.isIntegralNumber() || !yearNode.canConvertToInt()) {
            throw new IllegalArgumentException("leaveYear must be an integer between 2000 and 2100.");
        }
        int leaveYear = yearNode.asInt();
        if (leaveYear < MIN_YEAR || leaveYear > MAX_YEAR) {
            throw new IllegalArgumentException("leaveYear must be between 2000 and 2100.");
        }

        JsonNode daysNode = root.get("days");
        BigDecimal days = validateDaysNode(daysNode);

        String reason = "";
        JsonNode reasonNode = root.get("reason");
        if (reasonNode != null && !reasonNode.isNull()) {
            if (!reasonNode.isString()) {
                throw new IllegalArgumentException("reason must be a string.");
            }
            reason = sanitizeReason(reasonNode.asString());
        }

        return new LeaveRequestPayload(leaveYear, days, reason);
    }

    public static BigDecimal validateDaysNode(JsonNode daysNode) {
        if (daysNode == null || !daysNode.isNumber()) {
            throw new IllegalArgumentException("days must be a positive number with at most 2 decimal places.");
        }
        BigDecimal raw = daysNode.decimalValue();
        return validateDays(raw);
    }

    public static BigDecimal validateDays(BigDecimal raw) {
        if (raw == null || raw.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("days must be positive.");
        }
        if (raw.scale() > 2) {
            throw new IllegalArgumentException("days must have at most 2 decimal places.");
        }
        if (raw.compareTo(MAX_DAYS) > 0) {
            throw new IllegalArgumentException("days must not exceed " + MAX_DAYS + ".");
        }
        try {
            return raw.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("days must have at most 2 decimal places.", ex);
        }
    }

    public static String sanitizeReason(String rawReason) {
        if (rawReason == null) {
            return "";
        }
        String sanitized = CONTROL_CHARS.matcher(rawReason).replaceAll(" ").trim();
        if (sanitized.length() > MAX_REASON_LENGTH) {
            throw new IllegalArgumentException("reason must not exceed " + MAX_REASON_LENGTH + " characters.");
        }
        return sanitized;
    }

    public static String toCanonicalJson(LeaveRequestPayload payload) {
        return STRICT_MAPPER.writeValueAsString(payload);
    }
}
