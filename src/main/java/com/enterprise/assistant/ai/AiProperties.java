package com.enterprise.assistant.ai;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.ai")
public record AiProperties(@NotBlank String provider, @NotBlank String baseUrl,
                           String embeddingBaseUrl,
                           @NotBlank String apiKey, String embeddingApiKey,
                           @NotBlank String chatModel,
                           @NotBlank String embeddingModel, @Positive int embeddingDimensions) {
    @ConstructorBinding
    public AiProperties {
    }

    public AiProperties(String provider, String baseUrl, String apiKey,
                        String chatModel, String embeddingModel, int embeddingDimensions) {
        this(provider, baseUrl, null, apiKey, null, chatModel, embeddingModel, embeddingDimensions);
    }

    public String effectiveEmbeddingBaseUrl() {
        return (embeddingBaseUrl != null && !embeddingBaseUrl.isBlank()) ? embeddingBaseUrl : baseUrl;
    }

    public String effectiveEmbeddingApiKey() {
        return (embeddingApiKey != null && !embeddingApiKey.isBlank()) ? embeddingApiKey : null;
    }

    @Override
    public String toString() {
        return "AiProperties[provider=" + provider + "]";
    }
}
