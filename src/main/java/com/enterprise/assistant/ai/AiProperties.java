package com.enterprise.assistant.ai;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.ai")
public record AiProperties(@NotBlank String provider, @NotBlank String baseUrl,
                           @NotBlank String apiKey, @NotBlank String chatModel,
                           @NotBlank String embeddingModel, @Positive int embeddingDimensions) {
    @Override
    public String toString() {
        return "AiProperties[provider=" + provider + "]";
    }
}
