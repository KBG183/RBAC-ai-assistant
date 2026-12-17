package com.enterprise.assistant.personal;

/**
 * Fail-closed exception thrown when mandatory audit logging fails.
 */
public class AuditLoggingFailureException extends RuntimeException {

    public AuditLoggingFailureException(String message, Throwable cause) {
        super(message, cause);
    }
}
