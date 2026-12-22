package com.enterprise.assistant.rag;

import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class DocumentUploadService {
    /**
     * Request byte ceiling (1 MiB) protects HTTP/memory footprint.
     * Independently, {@link DocumentChunker} defaults (100 chunks x 800 chars, overlap 100)
     * impose an effective text ceiling of roughly 70,100 chars (~7-8 ten-thousand chars)
     * before returning {@link DocumentUploadFailureCode#CHUNK_LIMIT_EXCEEDED}.
     */
    public static final long MAX_FILE_BYTES = 1_048_576L; // 1 MiB
    public static final int MAX_TITLE_CHARS = 255;
    public static final int MAX_ROLE_LEVEL = 100;
    public static final int DEFAULT_MAX_CONCURRENT_UPLOADS = 2;

    private static final Pattern DEPT_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{0,49}$");
    private static final Pattern SAFE_FILENAME_PATTERN = Pattern.compile("^[A-Za-z0-9_-][A-Za-z0-9._-]{0,119}\\.(txt|md)$", Pattern.CASE_INSENSITIVE);
    private static final Set<String> ALLOWED_CONTENT_TYPES = Set.of(
            "text/plain",
            "text/markdown",
            "text/x-markdown"
    );

    private final DocumentChunker chunker;
    private final DocumentIngestionService ingestionService;
    private final DocumentUploadAuditService auditService;
    private final Semaphore concurrencyLimiter;

    @Autowired
    public DocumentUploadService(
            DocumentChunker chunker,
            DocumentIngestionService ingestionService,
            DocumentUploadAuditService auditService) {
        this(chunker, ingestionService, auditService, DEFAULT_MAX_CONCURRENT_UPLOADS);
    }

    DocumentUploadService(
            DocumentChunker chunker,
            DocumentIngestionService ingestionService,
            DocumentUploadAuditService auditService,
            int maxConcurrentUploads) {
        this.chunker = Objects.requireNonNull(chunker, "chunker is required");
        this.ingestionService = Objects.requireNonNull(ingestionService, "ingestionService is required");
        this.auditService = Objects.requireNonNull(auditService, "auditService is required");
        if (maxConcurrentUploads <= 0) {
            throw new IllegalArgumentException("maxConcurrentUploads must be positive.");
        }
        this.concurrencyLimiter = new Semaphore(maxConcurrentUploads);
    }

    public DocumentUploadResponse upload(
            MultipartFile file,
            String rawTitle,
            String rawAllowedDept,
            int minRoleLevel,
            AssistantUserPrincipal actor) {
        long startedNanos = System.nanoTime();
        if (!concurrencyLimiter.tryAcquire()) {
            auditFailure(actor, DocumentUploadFailureCode.TOO_MANY_CONCURRENT_UPLOADS, startedNanos);
            throw new DocumentUploadException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    DocumentUploadFailureCode.TOO_MANY_CONCURRENT_UPLOADS,
                    "Too many concurrent document uploads.",
                    null,
                    true);
        }

        try {
            try {
                DocumentIngestionService.validateActor(actor);
            } catch (IllegalArgumentException ex) {
                throw new DocumentUploadException(
                        HttpStatus.UNAUTHORIZED,
                        DocumentUploadFailureCode.INVALID_PARAM_TYPE,
                        "Valid authenticated principal is required.",
                        ex);
            }
            String title = validateTitle(rawTitle);
            String allowedDept = validateDept(rawAllowedDept);
            if (minRoleLevel < 0 || minRoleLevel > MAX_ROLE_LEVEL) {
                throw new DocumentUploadException(
                        HttpStatus.BAD_REQUEST,
                        DocumentUploadFailureCode.INVALID_ROLE_LEVEL,
                        "minRoleLevel must be between 0 and " + MAX_ROLE_LEVEL + ".");
            }
            String sourcePath = validateAndBuildSourcePath(file);
            validateContentType(file);
            String content = readAndDecodeUtf8(file);
            List<DocumentIngestionService.Chunk> chunks = chunkDocument(content);

            long documentId;
            try {
                documentId = ingestionService.ingestAndAudit(
                        title, sourcePath, allowedDept, minRoleLevel, chunks, actor, startedNanos);
            } catch (DocumentIngestionService.EmbeddingCallException ex) {
                throw new DocumentUploadException(
                        HttpStatus.BAD_GATEWAY,
                        DocumentUploadFailureCode.EMBEDDING_FAILED,
                        "Embedding generation failed.",
                        ex);
            } catch (DocumentIngestionService.EmbeddingValidationException ex) {
                throw new DocumentUploadException(
                        HttpStatus.BAD_GATEWAY,
                        DocumentUploadFailureCode.EMBEDDING_DIMENSION_MISMATCH,
                        ex.getMessage(),
                        ex);
            } catch (RuntimeException ex) {
                throw new DocumentUploadException(
                        HttpStatus.INTERNAL_SERVER_ERROR,
                        DocumentUploadFailureCode.PERSISTENCE_FAILED,
                        "Document persistence failed.",
                        ex);
            }

            return new DocumentUploadResponse(
                    documentId, title, sourcePath, allowedDept, minRoleLevel, chunks.size());
        } catch (DocumentUploadException ex) {
            try {
                auditFailure(actor, ex.code(), startedNanos);
                ex.markAudited();
            } catch (RuntimeException auditEx) {
                IllegalStateException failure = new IllegalStateException("Mandatory audit logging failed.", auditEx);
                failure.addSuppressed(ex);
                throw failure;
            }
            throw ex;
        } finally {
            concurrencyLimiter.release();
        }
    }

    private void auditFailure(AssistantUserPrincipal actor, DocumentUploadFailureCode code, long startedNanos) {
        long latencyMs = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos));
        auditService.recordFailure(actor, code, latencyMs);
    }

    private static String validateTitle(String rawTitle) {
        if (rawTitle == null) {
            throw new DocumentUploadException(
                    HttpStatus.BAD_REQUEST, DocumentUploadFailureCode.INVALID_TITLE, "Document title is required.");
        }
        String trimmed = rawTitle.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_TITLE_CHARS) {
            throw new DocumentUploadException(
                    HttpStatus.BAD_REQUEST,
                    DocumentUploadFailureCode.INVALID_TITLE,
                    "Document title must be between 1 and " + MAX_TITLE_CHARS + " characters.");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new DocumentUploadException(
                        HttpStatus.BAD_REQUEST,
                        DocumentUploadFailureCode.INVALID_TITLE,
                        "Document title must not contain control characters.");
            }
        }
        return trimmed;
    }

    private static String validateDept(String rawAllowedDept) {
        if (rawAllowedDept == null) {
            throw new DocumentUploadException(
                    HttpStatus.BAD_REQUEST, DocumentUploadFailureCode.INVALID_DEPT, "allowedDept is required.");
        }
        String normalized = rawAllowedDept.trim().toUpperCase(Locale.ROOT);
        if (!DEPT_PATTERN.matcher(normalized).matches()) {
            throw new DocumentUploadException(
                    HttpStatus.BAD_REQUEST,
                    DocumentUploadFailureCode.INVALID_DEPT,
                    "allowedDept must match ^[A-Z][A-Z0-9_]{0,49}$.");
        }
        return normalized;
    }

    private static String validateAndBuildSourcePath(MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() <= 0) {
            throw new DocumentUploadException(
                    HttpStatus.BAD_REQUEST, DocumentUploadFailureCode.EMPTY_FILE, "Uploaded file must not be empty.");
        }
        if (file.getSize() > MAX_FILE_BYTES) {
            throw new DocumentUploadException(
                    HttpStatus.CONTENT_TOO_LARGE,
                    DocumentUploadFailureCode.FILE_TOO_LARGE,
                    "Uploaded file exceeds maximum size of " + MAX_FILE_BYTES + " bytes.");
        }
        String original = file.getOriginalFilename();
        if (original == null || original.isBlank()) {
            throw new DocumentUploadException(
                    HttpStatus.BAD_REQUEST, DocumentUploadFailureCode.INVALID_FILENAME, "Filename is required.");
        }
        if (original.contains("/") || original.contains("\\") || original.contains("..") || original.startsWith(".")) {
            throw new DocumentUploadException(
                    HttpStatus.BAD_REQUEST,
                    DocumentUploadFailureCode.INVALID_FILENAME,
                    "Filename contains disallowed path characters.");
        }
        for (int i = 0; i < original.length(); i++) {
            char c = original.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new DocumentUploadException(
                        HttpStatus.BAD_REQUEST,
                        DocumentUploadFailureCode.INVALID_FILENAME,
                        "Filename contains control characters.");
            }
        }
        String lower = original.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".txt") && !lower.endsWith(".md")) {
            throw new DocumentUploadException(
                    HttpStatus.BAD_REQUEST,
                    DocumentUploadFailureCode.BAD_EXTENSION,
                    "Only .txt and .md files are allowed.");
        }
        if (!SAFE_FILENAME_PATTERN.matcher(original).matches()) {
            throw new DocumentUploadException(
                    HttpStatus.BAD_REQUEST,
                    DocumentUploadFailureCode.INVALID_FILENAME,
                    "Filename must match ^[A-Za-z0-9_-][A-Za-z0-9._-]{0,119}\\.(txt|md)$.");
        }
        return "upload/" + original;
    }

    private static void validateContentType(MultipartFile file) {
        String contentType = file.getContentType();
        if (contentType == null || contentType.isBlank()) {
            throw new DocumentUploadException(
                    HttpStatus.BAD_REQUEST,
                    DocumentUploadFailureCode.BAD_CONTENT_TYPE,
                    "Content-Type header is required.");
        }
        int semicolon = contentType.indexOf(';');
        String mediaType = (semicolon >= 0 ? contentType.substring(0, semicolon) : contentType)
                .trim()
                .toLowerCase(Locale.ROOT);
        if (!ALLOWED_CONTENT_TYPES.contains(mediaType)) {
            throw new DocumentUploadException(
                    HttpStatus.BAD_REQUEST,
                    DocumentUploadFailureCode.BAD_CONTENT_TYPE,
                    "Only text/plain and text/markdown content types are allowed.");
        }
    }

    private static String readAndDecodeUtf8(MultipartFile file) {
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            throw new DocumentUploadException(
                    HttpStatus.BAD_REQUEST,
                    DocumentUploadFailureCode.MALFORMED_MULTIPART,
                    "Failed to read uploaded file bytes.",
                    ex);
        }
        if (bytes.length == 0) {
            throw new DocumentUploadException(
                    HttpStatus.BAD_REQUEST, DocumentUploadFailureCode.EMPTY_FILE, "Uploaded file must not be empty.");
        }
        if (bytes.length > MAX_FILE_BYTES) {
            throw new DocumentUploadException(
                    HttpStatus.CONTENT_TOO_LARGE,
                    DocumentUploadFailureCode.FILE_TOO_LARGE,
                    "Uploaded file exceeds maximum size of " + MAX_FILE_BYTES + " bytes.");
        }

        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        CharBuffer decoded;
        try {
            decoded = decoder.decode(ByteBuffer.wrap(bytes));
        } catch (CharacterCodingException ex) {
            throw new DocumentUploadException(
                    HttpStatus.BAD_REQUEST,
                    DocumentUploadFailureCode.INVALID_UTF8,
                    "Uploaded file is not valid UTF-8.",
                    ex);
        }

        String text = decoded.toString();
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\0' || (c < 0x20 && c != '\n' && c != '\r' && c != '\t' && c != '\f') || c == 0x7F) {
                throw new DocumentUploadException(
                        HttpStatus.BAD_REQUEST,
                        DocumentUploadFailureCode.DISALLOWED_CONTROL_CHAR,
                        "Uploaded file contains disallowed control characters.");
            }
        }
        if (text.isBlank()) {
            throw new DocumentUploadException(
                    HttpStatus.BAD_REQUEST,
                    DocumentUploadFailureCode.EMPTY_CONTENT,
                    "Uploaded file must not be blank.");
        }
        return text;
    }

    private List<DocumentIngestionService.Chunk> chunkDocument(String content) {
        try {
            return chunker.chunk(content);
        } catch (DocumentChunker.ChunkLimitExceededException ex) {
            String message = ex.getMessage() != null ? ex.getMessage() : "Document exceeds maximum chunk count.";
            throw new DocumentUploadException(
                    HttpStatus.BAD_REQUEST, DocumentUploadFailureCode.CHUNK_LIMIT_EXCEEDED, message, ex);
        } catch (IllegalArgumentException ex) {
            String message = ex.getMessage() != null ? ex.getMessage() : "Invalid document content.";
            throw new DocumentUploadException(
                    HttpStatus.BAD_REQUEST, DocumentUploadFailureCode.EMPTY_CONTENT, message, ex);
        }
    }
}
