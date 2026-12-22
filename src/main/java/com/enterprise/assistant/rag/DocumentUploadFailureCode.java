package com.enterprise.assistant.rag;

/**
 * Fixed enum of audit failure reason codes for document uploads to prevent log injection.
 */
public enum DocumentUploadFailureCode {
    EMPTY_FILE,
    FILE_TOO_LARGE,
    INVALID_FILENAME,
    BAD_EXTENSION,
    BAD_CONTENT_TYPE,
    INVALID_UTF8,
    DISALLOWED_CONTROL_CHAR,
    INVALID_TITLE,
    INVALID_DEPT,
    INVALID_ROLE_LEVEL,
    CHUNK_LIMIT_EXCEEDED,
    EMPTY_CONTENT,
    MISSING_PART,
    MISSING_PARAM,
    INVALID_PARAM_TYPE,
    MALFORMED_MULTIPART,
    TOO_MANY_CONCURRENT_UPLOADS,
    EMBEDDING_FAILED,
    EMBEDDING_DIMENSION_MISMATCH,
    PERSISTENCE_FAILED
}
