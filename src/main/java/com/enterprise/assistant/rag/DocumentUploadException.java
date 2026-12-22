package com.enterprise.assistant.rag;

import java.util.Objects;
import org.springframework.http.HttpStatus;

public class DocumentUploadException extends RuntimeException {
    private final HttpStatus status;
    private final DocumentUploadFailureCode code;
    private boolean audited;

    public DocumentUploadException(HttpStatus status, DocumentUploadFailureCode code, String message) {
        this(status, code, message, null, false);
    }

    public DocumentUploadException(HttpStatus status, DocumentUploadFailureCode code, String message, Throwable cause) {
        this(status, code, message, cause, false);
    }

    public DocumentUploadException(
            HttpStatus status,
            DocumentUploadFailureCode code,
            String message,
            Throwable cause,
            boolean audited) {
        super(message, cause);
        this.status = Objects.requireNonNull(status, "status is required");
        this.code = Objects.requireNonNull(code, "code is required");
        this.audited = audited;
    }

    public HttpStatus status() {
        return status;
    }

    public DocumentUploadFailureCode code() {
        return code;
    }

    public boolean isAudited() {
        return audited;
    }

    public void markAudited() {
        this.audited = true;
    }
}
