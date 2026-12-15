package com.enterprise.assistant.ai;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration(proxyBeanMethods = false)
class AiClientConfig {
    private static final Logger log = LoggerFactory.getLogger(AiClientConfig.class);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(60);
    private static final Set<String> SUPPORTED_PROVIDERS = Set.of("ollama", "openai", "openai-compatible");

    @Bean
    ValidatedAiConfig validatedAiConfig(AiProperties properties) {
        String normalizedProvider = normalizeProvider(properties.provider());
        String chatApiKey = properties.apiKey().trim();
        URI chatUri = validateBaseUrl(properties.baseUrl(), normalizedProvider);
        URI embeddingUri = validateBaseUrl(properties.effectiveEmbeddingBaseUrl(), normalizedProvider);
        String embeddingApiKey = resolveEmbeddingApiKey(
                chatUri, embeddingUri, chatApiKey, properties.effectiveEmbeddingApiKey());
        return new ValidatedAiConfig(
                normalizedProvider, chatUri.toString(), chatApiKey, embeddingUri.toString(), embeddingApiKey);
    }

    @Bean
    AiProviderDescriptor aiProviderDescriptor(ValidatedAiConfig config, AiProperties properties) {
        return new AiProviderDescriptor(
                config.provider(), properties.chatModel(), properties.embeddingModel(), properties.embeddingDimensions());
    }

    @Bean
    @Primary
    RestClient aiRestClient(ValidatedAiConfig config) {
        return buildRestClient(config.chatUrl(), config.chatApiKey());
    }

    @Bean("embeddingRestClient")
    RestClient embeddingRestClient(ValidatedAiConfig config) {
        return buildRestClient(config.embeddingUrl(), config.embeddingApiKey());
    }

    record ValidatedAiConfig(
            String provider, String chatUrl, String chatApiKey, String embeddingUrl, String embeddingApiKey) {
        @Override
        public String toString() {
            return "ValidatedAiConfig[provider=" + provider + "]";
        }
    }

    private static String resolveEmbeddingApiKey(
            URI chatUri, URI embeddingUri, String chatApiKey, String explicitEmbeddingApiKey) {
        if (explicitEmbeddingApiKey != null && !explicitEmbeddingApiKey.isBlank()) {
            return explicitEmbeddingApiKey.trim();
        }
        if (sameOrigin(chatUri, embeddingUri)) {
            log.info("Embedding endpoint shares origin with chat endpoint; reusing chat API key.");
            return chatApiKey;
        }
        throw new IllegalArgumentException(
                "Cross-origin embedding-base-url requires an explicit embedding-api-key.");
    }

    private static boolean sameOrigin(URI left, URI right) {
        if (left == null || right == null
                || left.getScheme() == null || right.getScheme() == null
                || left.getHost() == null || right.getHost() == null) {
            return false;
        }
        return left.getScheme().equalsIgnoreCase(right.getScheme())
                && left.getHost().equalsIgnoreCase(right.getHost())
                && effectivePort(left) == effectivePort(right);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() != -1) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static String normalizeProvider(String provider) {
        if (provider == null) {
            throw new IllegalArgumentException("AI provider must not be null.");
        }
        String normalized = provider.trim().toLowerCase();
        if (!SUPPORTED_PROVIDERS.contains(normalized)) {
            throw new IllegalArgumentException("Unsupported AI provider profile: " + provider);
        }
        return normalized;
    }

    private static RestClient buildRestClient(String validatedBaseUrl, String validatedApiKey) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(READ_TIMEOUT);

        return RestClient.builder()
                .requestFactory(requestFactory)
                .baseUrl(validatedBaseUrl)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + validatedApiKey)
                .build();
    }

    private static URI validateBaseUrl(String rawUrl, String normalizedProvider) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("AI base-url must not be null or blank.");
        }
        String trimmed = rawUrl.trim();
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("AI base-url is malformed.");
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException("AI base-url must use http or https scheme.");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("AI base-url must include a valid host.");
        }
        if (uri.getUserInfo() != null) {
            throw new IllegalArgumentException("AI base-url must not embed credentials.");
        }
        if ("openai".equals(normalizedProvider) && !"https".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException("OpenAI provider requires https base-url.");
        }
        return uri;
    }

    public record AiProviderDescriptor(
            String provider, String chatModel, String embeddingModel, int embeddingDimensions) {}
}
