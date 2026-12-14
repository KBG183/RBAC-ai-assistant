package com.enterprise.assistant.ai;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

class AiProfileConfigTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(TestAiConfig.class, AiClientConfig.class);

    @Test
    void ollamaProfileBindsLocalDefaults() {
        runner.withPropertyValues("spring.profiles.active=ollama")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    AiProperties props = context.getBean(AiProperties.class);
                    AiClientConfig.AiProviderDescriptor descriptor =
                            context.getBean(AiClientConfig.AiProviderDescriptor.class);
                    assertThat(props.provider()).isEqualTo("ollama");
                    assertThat(props.baseUrl()).isEqualTo("http://localhost:11434/v1");
                    assertThat(descriptor.chatModel()).isEqualTo("qwen4-unbound-128k");
                    assertThat(descriptor.embeddingModel()).isEqualTo("bge-m3");
                });
    }

    @Test
    void openaiProfileBindsConfiguredCloudSettings() {
        runner.withPropertyValues(
                        "spring.profiles.active=openai",
                        "AI_API_KEY=test-openai-key",
                        "AI_CHAT_MODEL=gpt-4o-mini",
                        "AI_EMBEDDING_MODEL=text-embedding-3-small")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    AiProperties props = context.getBean(AiProperties.class);
                    AiClientConfig.AiProviderDescriptor descriptor =
                            context.getBean(AiClientConfig.AiProviderDescriptor.class);
                    assertThat(props.provider()).isEqualTo("openai");
                    assertThat(props.baseUrl()).isEqualTo("https://api.openai.com/v1");
                    assertThat(descriptor.chatModel()).isEqualTo("gpt-4o-mini");
                    assertThat(descriptor.embeddingModel()).isEqualTo("text-embedding-3-small");
                });
    }

    @Test
    void rejectsUnsupportedProviderProfile() {
        runner.withPropertyValues(
                        "app.ai.provider=unsupported-vendor",
                        "app.ai.base-url=http://localhost:11434/v1",
                        "app.ai.api-key=test-key",
                        "app.ai.chat-model=m",
                        "app.ai.embedding-model=e",
                        "app.ai.embedding-dimensions=1024")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void rejectsNonHttpsOpenAiBaseUrl() {
        runner.withPropertyValues(
                        "app.ai.provider=openai",
                        "app.ai.base-url=http://api.openai.com/v1",
                        "app.ai.api-key=test-key",
                        "app.ai.chat-model=gpt-4o-mini",
                        "app.ai.embedding-model=text-embedding-3-small",
                        "app.ai.embedding-dimensions=1024")
                .run(context -> assertThat(context).hasFailed());
    }

    @Configuration
    @EnableConfigurationProperties(AiProperties.class)
    static class TestAiConfig {}
}
