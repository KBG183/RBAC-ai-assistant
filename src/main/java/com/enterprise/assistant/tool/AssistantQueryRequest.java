package com.enterprise.assistant.tool;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request DTO for unified intent-routed assistant queries.
 */
public record AssistantQueryRequest(@NotBlank @Size(max = 2000) String query) {}
