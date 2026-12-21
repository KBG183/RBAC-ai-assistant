package com.enterprise.assistant.tool;

/**
 * Thrown when LLM intent routing emits malformed JSON, disallowed keys, or invalid arguments.
 */
public class InvalidToolDecisionException extends RuntimeException {
    public InvalidToolDecisionException(String message) {
        super(message);
    }

    public InvalidToolDecisionException(String message, Throwable cause) {
        super(message, cause);
    }
}
