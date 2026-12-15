package com.enterprise.assistant.ai;

import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class OpenAiCompatibleEmbeddingClient implements EmbeddingClient {
    private final RestClient client;
    private final AiProperties properties;

    public OpenAiCompatibleEmbeddingClient(
            @Qualifier("embeddingRestClient") RestClient client,
            AiProperties properties) {
        this.client = client;
        this.properties = properties;
    }

    @Override
    public float[] embed(String text) {
        String normalizedProvider = properties.provider() == null
                ? ""
                : properties.provider().trim().toLowerCase();
        Object requestBody = ("openai".equals(normalizedProvider) || "openai-compatible".equals(normalizedProvider))
                ? new DimensionRequest(properties.embeddingModel(), text, properties.embeddingDimensions())
                : new Request(properties.embeddingModel(), text);
        Response response = client.post().uri("/embeddings")
                .body(requestBody)
                .retrieve().body(Response.class);
        if (response == null || response.data() == null || response.data().size() != 1
                || response.data().get(0) == null) {
            throw new IllegalStateException("Expected one embedding from the AI provider.");
        }
        float[] vector = response.data().get(0).embedding();
        if (vector == null || vector.length != properties.embeddingDimensions()) {
            throw new IllegalStateException("Unexpected embedding dimensions from the AI provider.");
        }
        return vector;
    }

    private record Request(String model, String input) {}
    private record DimensionRequest(String model, String input, int dimensions) {}
    private record Response(List<Item> data) {}
    private record Item(float[] embedding) {}
}
