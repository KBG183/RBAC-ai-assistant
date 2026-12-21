package com.enterprise.assistant.tool;

import java.util.Map;

/**
 * Immutable, validated routing decision emitted by {@link ToolIntentRouter}.
 */
public record ToolRouteDecision(ToolIntent intent, Map<String, Object> arguments) {
    public ToolRouteDecision {
        arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
    }
}
