package com.enterprise.assistant.ai;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OpenAiCompatibleEmbeddingClientTest {

    @Test
    void includesDimensionsForOpenAiProvider() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com/v1");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        AiProperties props = new AiProperties(
                "openai", "https://api.openai.com/v1", "test-key",
                "gpt-4o-mini", "text-embedding-3-small", 1024);
        OpenAiCompatibleEmbeddingClient client = new OpenAiCompatibleEmbeddingClient(builder.build(), props);

        String responseJson = "{\"data\":[{\"embedding\":" + zeroVectorJson(1024) + "}]}";
        server.expect(requestTo("https://api.openai.com/v1/embeddings"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(containsString("\"dimensions\":1024")))
                .andRespond(withSuccess(responseJson, MediaType.APPLICATION_JSON));

        float[] result = client.embed("hello");
        assertThat(result).hasSize(1024);
        server.verify();
    }

    @Test
    void omitsDimensionsForOllamaProvider() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://localhost:11434/v1");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        AiProperties props = new AiProperties(
                "ollama", "http://localhost:11434/v1", "ollama",
                "qwen4-unbound-128k", "bge-m3", 1024);
        OpenAiCompatibleEmbeddingClient client = new OpenAiCompatibleEmbeddingClient(builder.build(), props);

        String responseJson = "{\"data\":[{\"embedding\":" + zeroVectorJson(1024) + "}]}";
        server.expect(requestTo("http://localhost:11434/v1/embeddings"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(not(containsString("dimensions"))))
                .andRespond(withSuccess(responseJson, MediaType.APPLICATION_JSON));

        float[] result = client.embed("hello");
        assertThat(result).hasSize(1024);
        server.verify();
    }

    private static String zeroVectorJson(int size) {
        double[] values = new double[size];
        return Arrays.toString(values);
    }
}
