package com.enterprise.assistant.tool;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.security.concurrent.DelegatingSecurityContextRunnable;

/**
 * Bounded executor configuration for SSE assistant streaming.
 * Uses a small fixed pool and queue so saturated clients fail fast with HTTP 503.
 */
@Configuration
public class AssistantStreamConfig {
    @Bean(name = "assistantStreamExecutor")
    TaskExecutor assistantStreamExecutor(
            @Value("${app.assistant.sse-core-pool:2}") int corePool,
            @Value("${app.assistant.sse-max-pool:4}") int maxPool,
            @Value("${app.assistant.sse-queue-capacity:16}") int queueCapacity) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(Math.max(1, corePool));
        executor.setMaxPoolSize(Math.max(Math.max(1, corePool), maxPool));
        executor.setQueueCapacity(Math.max(0, queueCapacity));
        executor.setThreadNamePrefix("assistant-sse-");
        executor.setTaskDecorator(DelegatingSecurityContextRunnable::new);
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.initialize();
        return executor;
    }
}
