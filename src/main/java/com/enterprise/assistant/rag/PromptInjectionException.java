package com.enterprise.assistant.rag;

/**
 * Raised when a user query contains disallowed prompt-injection instructions.
 */
public class PromptInjectionException extends IllegalArgumentException {
    public PromptInjectionException(String message) {
        super(message);
    }
}
