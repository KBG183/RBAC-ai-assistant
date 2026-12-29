package com.enterprise.assistant.tool;

import com.enterprise.assistant.ai.AiProperties;
import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.rag.PromptInjectionException;
import com.enterprise.assistant.rag.PromptInjectionGuard;
import com.enterprise.assistant.rag.RagQueryResponse;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * SSE streaming endpoint for the demo chat UI.
 *
 * <p>Note: Part 16-17 emits validated responses from {@link AssistantOrchestratorService#handleQuery}
 * in deterministic chunk segments to preserve the existing non-streaming {@code ChatClient} contract.
 * Therefore {@code done.latencyMs} reflects total response generation latency rather than TTFT.
 */
@RestController
@RequestMapping("/api/assistant")
public class AssistantStreamController {
    private enum StreamState {
        NEW, RUNNING, COMPLETED
    }

    private final AssistantOrchestratorService orchestratorService;
    private final PromptInjectionGuard promptInjectionGuard;
    private final AuditLogRepository auditLogs;
    private final AiProperties aiProperties;
    private final TaskExecutor streamExecutor;
    private final long timeoutMs;
    private final int chunkSize;
    private final int maxConcurrentPerUser;
    private final ConcurrentHashMap<Long, AtomicInteger> activeStreamsByUser = new ConcurrentHashMap<>();

    public AssistantStreamController(
            AssistantOrchestratorService orchestratorService,
            PromptInjectionGuard promptInjectionGuard,
            AuditLogRepository auditLogs,
            AiProperties aiProperties,
            @Qualifier("assistantStreamExecutor") TaskExecutor streamExecutor,
            @Value("${app.assistant.sse-timeout-ms:60000}") long timeoutMs,
            @Value("${app.assistant.sse-chunk-size:64}") int chunkSize,
            @Value("${app.assistant.sse-max-concurrent-per-user:1}") int maxConcurrentPerUser) {
        this.orchestratorService = Objects.requireNonNull(orchestratorService, "orchestratorService is required");
        this.promptInjectionGuard = Objects.requireNonNull(promptInjectionGuard, "promptInjectionGuard is required");
        this.auditLogs = Objects.requireNonNull(auditLogs, "auditLogs is required");
        this.aiProperties = Objects.requireNonNull(aiProperties, "aiProperties is required");
        this.streamExecutor = Objects.requireNonNull(streamExecutor, "streamExecutor is required");
        this.timeoutMs = Math.max(1_000L, timeoutMs);
        this.chunkSize = Math.max(1, chunkSize);
        this.maxConcurrentPerUser = Math.max(1, maxConcurrentPerUser);
    }

    @PostMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @Valid @RequestBody AssistantQueryRequest request,
            @AuthenticationPrincipal AssistantUserPrincipal principal,
            HttpServletResponse response) {
        if (principal == null || principal.userId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication is required.");
        }
        String requestId = UUID.randomUUID().toString();
        long startedNanos = System.nanoTime();

        // Pre-stream fail-closed validation on request thread before returning SseEmitter.
        try {
            promptInjectionGuard.validateAndSanitizeQuery(request.query());
        } catch (PromptInjectionException ex) {
            recordMandatoryStreamAudit(principal, requestId, "PRE_STREAM_BLOCKED:" + ex.getClass().getSimpleName(), startedNanos);
            throw ex;
        }

        if (!tryAcquireSlot(principal.userId())) {
            recordMandatoryStreamAudit(principal, requestId, "PRE_STREAM_RATE_LIMITED", startedNanos);
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS, "Too many concurrent streaming requests for user.");
        }

        response.setHeader("Cache-Control", "no-store, no-cache, no-transform");
        response.setHeader("X-Accel-Buffering", "no");

        SseEmitter emitter = new SseEmitter(timeoutMs);
        AtomicReference<StreamState> state = new AtomicReference<>(StreamState.NEW);
        AtomicBoolean slotReleased = new AtomicBoolean(false);
        AtomicBoolean clientDisconnected = new AtomicBoolean(false);
        AssistantUserPrincipal capturedPrincipal = principal;
        AssistantQueryRequest capturedRequest = new AssistantQueryRequest(request.query());

        Runnable releaseSlot = () -> {
            if (slotReleased.compareAndSet(false, true)) {
                releaseUserSlot(capturedPrincipal.userId());
            }
        };

        FutureTask<Void> task = new FutureTask<>(() -> {
            if (!state.compareAndSet(StreamState.NEW, StreamState.RUNNING)) {
                releaseSlot.run();
                return null;
            }
            try {
                AssistantQueryResponse result = orchestratorService.handleQuery(capturedRequest, capturedPrincipal);
                if (state.get() != StreamState.RUNNING || clientDisconnected.get()) {
                    recordStreamAudit(capturedPrincipal, requestId, "CLIENT_DISCONNECTED_BEFORE_SEND", startedNanos);
                    return null;
                }

                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("intent", result.intent().name());
                meta.put("requestId", requestId);
                meta.put("modelProvider", aiProperties.provider());
                meta.put("modelName", aiProperties.chatModel());
                if (!sendEvent(emitter, "meta", meta, state, clientDisconnected)) {
                    recordStreamAudit(capturedPrincipal, requestId, "CLIENT_DISCONNECTED_META", startedNanos);
                    return null;
                }

                String answer = result.answer() == null ? "" : result.answer();
                int idx = 0;
                while (idx < answer.length()) {
                    if (state.get() != StreamState.RUNNING || clientDisconnected.get() || Thread.currentThread().isInterrupted()) {
                        recordStreamAudit(capturedPrincipal, requestId, "CLIENT_DISCONNECTED_TOKEN", startedNanos);
                        return null;
                    }
                    int remainingCodePoints = answer.codePointCount(idx, answer.length());
                    int step = Math.min(chunkSize, remainingCodePoints);
                    int end = answer.offsetByCodePoints(idx, step);
                    if (!sendEvent(emitter, "token", Map.of("text", answer.substring(idx, end)), state, clientDisconnected)) {
                        recordStreamAudit(capturedPrincipal, requestId, "CLIENT_DISCONNECTED_TOKEN", startedNanos);
                        return null;
                    }
                    idx = end;
                }

                List<RagQueryResponse.Citation> citations = result.ragResponse() != null && result.ragResponse().citations() != null
                        ? result.ragResponse().citations()
                        : List.of();
                if (!citations.isEmpty()) {
                    if (!sendEvent(emitter, "citations", citations, state, clientDisconnected)) {
                        recordStreamAudit(capturedPrincipal, requestId, "CLIENT_DISCONNECTED_CITATIONS", startedNanos);
                        return null;
                    }
                }

                if (result.approvalDraft() != null) {
                    if (!sendEvent(emitter, "approval_draft", result.approvalDraft(), state, clientDisconnected)) {
                        recordStreamAudit(capturedPrincipal, requestId, "CLIENT_DISCONNECTED_DRAFT", startedNanos);
                        return null;
                    }
                }

                long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
                Map<String, Object> donePayload = Map.of("latencyMs", latencyMs, "status", "COMPLETED");
                if (sendEvent(emitter, "done", donePayload, state, clientDisconnected)) {
                    completeQuietly(emitter, state);
                }
            } catch (RuntimeException ex) {
                recordStreamAudit(capturedPrincipal, requestId, "STREAM_ERROR:" + ex.getClass().getSimpleName(), startedNanos);
                if (!clientDisconnected.get() && state.get() == StreamState.RUNNING) {
                    Map<String, String> errPayload = Map.of(
                            "code", "STREAM_FAILED",
                            "message", "Failed to complete assistant streaming response.");
                    if (sendEvent(emitter, "error", errPayload, state, clientDisconnected)) {
                        completeQuietly(emitter, state);
                    }
                }
            } finally {
                // Never call complete() after IOException; container handles transport error termination.
                releaseSlot.run();
            }
            return null;
        });

        emitter.onCompletion(() -> {
            state.set(StreamState.COMPLETED);
            task.cancel(true);
            releaseSlot.run();
        });
        emitter.onTimeout(() -> {
            if (state.compareAndSet(StreamState.NEW, StreamState.COMPLETED)
                    || state.compareAndSet(StreamState.RUNNING, StreamState.COMPLETED)) {
                recordStreamAudit(capturedPrincipal, requestId, "STREAM_TIMEOUT", startedNanos);
            }
            task.cancel(true);
            releaseSlot.run();
        });
        emitter.onError(ex -> {
            clientDisconnected.set(true);
            state.set(StreamState.COMPLETED);
            task.cancel(true);
            releaseSlot.run();
        });

        try {
            streamExecutor.execute(task);
        } catch (RejectedExecutionException ex) {
            state.set(StreamState.COMPLETED);
            releaseSlot.run();
            recordMandatoryStreamAudit(capturedPrincipal, requestId, "PRE_STREAM_EXECUTOR_REJECTED", startedNanos);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Assistant streaming executor is saturated.");
        }
        return emitter;
    }

    @ExceptionHandler(PromptInjectionException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public AssistantController.ErrorResponse handlePromptInjection(PromptInjectionException ex) {
        return new AssistantController.ErrorResponse("PROMPT_INJECTION_REJECTED", ex.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public AssistantController.ErrorResponse handleIllegalArgument(IllegalArgumentException ex) {
        return new AssistantController.ErrorResponse("INVALID_REQUEST", ex.getMessage());
    }

    private boolean sendEvent(
            SseEmitter emitter,
            String name,
            Object data,
            AtomicReference<StreamState> state,
            AtomicBoolean clientDisconnected) {
        if (state.get() != StreamState.RUNNING || clientDisconnected.get()) {
            return false;
        }
        try {
            emitter.send(SseEmitter.event().name(name).data(data));
            return true;
        } catch (IOException | IllegalStateException ex) {
            clientDisconnected.set(true);
            state.set(StreamState.COMPLETED);
            return false;
        }
    }

    private static void completeQuietly(SseEmitter emitter, AtomicReference<StreamState> state) {
        if (state.compareAndSet(StreamState.RUNNING, StreamState.COMPLETED)) {
            emitter.complete();
        }
    }

    private boolean tryAcquireSlot(long userId) {
        AtomicBoolean acquired = new AtomicBoolean(false);
        activeStreamsByUser.compute(userId, (ignored, current) -> {
            if (current == null) {
                acquired.set(true);
                return new AtomicInteger(1);
            }
            if (current.get() >= maxConcurrentPerUser) {
                return current;
            }
            current.incrementAndGet();
            acquired.set(true);
            return current;
        });
        return acquired.get();
    }

    private void releaseUserSlot(long userId) {
        activeStreamsByUser.computeIfPresent(userId, (ignored, current) -> {
            int remaining = current.decrementAndGet();
            return remaining <= 0 ? null : current;
        });
    }

    private void recordMandatoryStreamAudit(
            AssistantUserPrincipal principal,
            String requestId,
            String outcome,
            long startedNanos) {
        long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
        auditLogs.insert(
                principal.userId(),
                principal.username(),
                principal.deptCode(),
                principal.roleLevel(),
                "ASSISTANT_STREAM:" + requestId,
                List.of(),
                outcome,
                aiProperties.provider(),
                aiProperties.chatModel(),
                latencyMs);
    }

    private void recordStreamAudit(
            AssistantUserPrincipal principal,
            String requestId,
            String outcome,
            long startedNanos) {
        long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
        try {
            auditLogs.insert(
                    principal.userId(),
                    principal.username(),
                    principal.deptCode(),
                    principal.roleLevel(),
                    "ASSISTANT_STREAM:" + requestId,
                    List.of(),
                    outcome,
                    aiProperties.provider(),
                    aiProperties.chatModel(),
                    latencyMs);
        } catch (RuntimeException ignored) {
            // Best-effort secondary stream lifecycle audit; orchestrator remains primary business audit.
        }
    }
}
