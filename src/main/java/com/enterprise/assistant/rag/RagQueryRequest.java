package com.enterprise.assistant.rag;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record RagQueryRequest(
        @NotBlank @Size(max = 2000) String query,
        @NotNull @Positive @Max(20) Integer topK) {}
