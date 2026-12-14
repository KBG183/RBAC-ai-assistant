package com.enterprise.assistant.ai;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration(proxyBeanMethods = false)
class AiClientConfig {
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(30);
    private static final Set<String> SUPPORTED_PROVIDERS = Set.of("ollama", "openai", "openai-compatible");

    @Bean
    AiProviderDescriptor aiProviderDescriptor(AiProperties properties) {
        String normalizedProvider = properties.provider().trim().toLowerCase();
        if (!SUPPORTED_PROVIDERS.contains(normalizedProvider)) {
            throw new IllegalArgumentException("Unsupported AI provider profile: " + properties.provider());
        }
        URI uri = URI.create(properties.baseUrl().trim());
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
        return new AiProviderDescriptor(
                normalizedProvider, properties.chatModel(), properties.embeddingModel(), properties.embeddingDimensions());
    }

    @Bean
    RestClient aiRestClient(AiProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(READ_TIMEOUT);

        return RestClient.builder()
                .requestFactory(requestFactory)
                .baseUrl(properties.baseUrl())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + properties.apiKey())
                .build();
    }

    public record AiProviderDescriptor(
            String provider, String chatModel, String embeddingModel, int embeddingDimensions) {}
}
