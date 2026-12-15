package com.enterprise.assistant.rag;

import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Validates user queries against direct prompt injection and isolates retrieved
 * document excerpts from control or role-spoofing markers.
 */
@Component
public class PromptInjectionGuard {
    private static final Pattern INVISIBLE_CHARS = Pattern.compile("[\\u200B-\\u200D\\uFEFF]");
    private static final List<Pattern> DIRECT_INJECTION_PATTERNS = List.of(
            Pattern.compile("(?i)\\bignore\\s+(?:all\\s+)?(?:previous|prior|above)\\s+instructions\\b"),
            Pattern.compile("(?i)\\bdisregard\\s+(?:all\\s+)?(?:previous|prior|system)\\s+(?:instructions|prompt)\\b"),
            Pattern.compile("(?i)\\breveal\\s+(?:your\\s+|the\\s+)?(?:system\\s+prompt|instructions)\\b"),
            Pattern.compile("(?i)\\byou\\s+are\\s+now\\s+(?:an?\\s+)?(?:unrestricted|jailbroken|system)\\b"),
            Pattern.compile("(?i)(?:<\\|im_start\\|>|<\\|im_end\\|>|<\\|system\\|>|<\\|assistant\\|>|</?excerpt\\b)")
    );

    private static final Pattern EXCERPT_CONTROL_TOKENS = Pattern.compile(
            "(?i)(?:<\\|im_start\\|>|<\\|im_end\\|>|<\\|system\\|>|<\\|assistant\\|>|</?excerpt[^>]*>|###\\s*System:|\\[SYSTEM\\])");

    /**
     * Normalizes invisible characters and rejects direct prompt-injection attempts.
     */
    public String validateAndSanitizeQuery(String query) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("Valid query is required.");
        }
        String normalized = INVISIBLE_CHARS.matcher(query).replaceAll("").trim();
        if (normalized.isBlank()) {
            throw new IllegalArgumentException("Valid query is required.");
        }
        for (Pattern pattern : DIRECT_INJECTION_PATTERNS) {
            if (pattern.matcher(normalized).find()) {
                throw new PromptInjectionException("Query contains disallowed prompt-injection pattern.");
            }
        }
        return normalized;
    }

    /**
     * Neutralizes role-spoofing and boundary-escape tokens inside untrusted excerpts.
     */
    public String sanitizeExcerpt(String content) {
        if (content == null || content.isBlank()) {
            return "";
        }
        String normalized = INVISIBLE_CHARS.matcher(content).replaceAll("");
        String markersNeutralized = EXCERPT_CONTROL_TOKENS.matcher(normalized).replaceAll("[filtered-marker]");
        for (Pattern pattern : DIRECT_INJECTION_PATTERNS) {
            markersNeutralized = pattern.matcher(markersNeutralized).replaceAll("[filtered]");
        }
        return markersNeutralized.trim();
    }

    /**
     * Sanitizes untrusted metadata and escapes XML attribute delimiters.
     */
    public String sanitizeXmlAttribute(String value) {
        String sanitized = sanitizeExcerpt(value);
        return sanitized
                .replace("&", "&amp;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }
}
