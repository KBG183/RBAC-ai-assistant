package com.enterprise.assistant.tool;

import com.enterprise.assistant.rag.PromptInjectionException;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import jakarta.validation.Valid;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

/**
 * REST endpoint for intent-routed AI assistant queries (RAG, personal tools, and HITL drafts).
 */
@RestController
@RequestMapping("/api/assistant")
public class AssistantController {
    private final AssistantOrchestratorService orchestratorService;

    public AssistantController(AssistantOrchestratorService orchestratorService) {
        this.orchestratorService = orchestratorService;
    }

    @PostMapping("/query")
    public AssistantQueryResponse query(
            @Valid @RequestBody AssistantQueryRequest request,
            @AuthenticationPrincipal AssistantUserPrincipal principal) {
        if (principal == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication is required.");
        }
        return orchestratorService.handleQuery(request, principal);
    }

    @ExceptionHandler(PromptInjectionException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse handlePromptInjection(PromptInjectionException ex) {
        return new ErrorResponse("PROMPT_INJECTION_REJECTED", ex.getMessage());
    }

    @ExceptionHandler(InvalidToolDecisionException.class)
    @ResponseStatus(HttpStatus.BAD_GATEWAY)
    public ErrorResponse handleInvalidToolDecision(InvalidToolDecisionException ex) {
        return new ErrorResponse("INVALID_TOOL_DECISION", "The AI router returned an invalid tool decision.");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse handleIllegalArgument(IllegalArgumentException ex) {
        return new ErrorResponse("INVALID_REQUEST", ex.getMessage());
    }

    @ExceptionHandler(RestClientException.class)
    public ResponseEntity<ErrorResponse> handleProviderError(RestClientException ex) {
        if (isTimeout(ex)) {
            return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT)
                    .body(new ErrorResponse("AI_PROVIDER_TIMEOUT", "The AI provider timed out."));
        }
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(new ErrorResponse("AI_PROVIDER_ERROR", "The AI provider failed to process the request."));
    }

    private static boolean isTimeout(Throwable ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor instanceof SocketTimeoutException || cursor instanceof HttpTimeoutException) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    public record ErrorResponse(String code, String message) {}
}
