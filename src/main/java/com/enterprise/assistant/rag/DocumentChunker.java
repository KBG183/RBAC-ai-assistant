package com.enterprise.assistant.rag;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Splits UTF-8 text documents into bounded chunks with page numbers while preserving
 * Unicode surrogate-pair boundaries and guaranteeing forward progress.
 */
@Component
public class DocumentChunker {
    public static final int DEFAULT_MAX_CHUNK_CHARS = 800;
    public static final int DEFAULT_OVERLAP_CHARS = 100;
    public static final int DEFAULT_MAX_CHUNKS = 100;

    /**
     * Raised when splitting a document would exceed {@link #maxChunks()}.
     * Extends {@link IllegalArgumentException} for backward compatibility.
     */
    public static class ChunkLimitExceededException extends IllegalArgumentException {
        public ChunkLimitExceededException(String message) {
            super(message);
        }
    }

    private final int maxChunkChars;
    private final int overlapChars;
    private final int maxChunks;

    public DocumentChunker() {
        this(DEFAULT_MAX_CHUNK_CHARS, DEFAULT_OVERLAP_CHARS, DEFAULT_MAX_CHUNKS);
    }

    public DocumentChunker(int maxChunkChars, int overlapChars, int maxChunks) {
        if (maxChunkChars <= 0) {
            throw new IllegalArgumentException("maxChunkChars must be positive.");
        }
        if (overlapChars < 0 || overlapChars >= maxChunkChars) {
            throw new IllegalArgumentException("overlapChars must be non-negative and smaller than maxChunkChars.");
        }
        if (maxChunks <= 0) {
            throw new IllegalArgumentException("maxChunks must be positive.");
        }
        this.maxChunkChars = maxChunkChars;
        this.overlapChars = overlapChars;
        this.maxChunks = maxChunks;
    }

    public int maxChunkChars() {
        return maxChunkChars;
    }

    public int overlapChars() {
        return overlapChars;
    }

    public int maxChunks() {
        return maxChunks;
    }

    public List<DocumentIngestionService.Chunk> chunk(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            throw new IllegalArgumentException("Document content must not be empty.");
        }
        String normalized = rawText.replace("\r\n", "\n").replace("\r", "\n");
        String[] pages = normalized.split("\f", -1);
        List<DocumentIngestionService.Chunk> result = new ArrayList<>();

        for (int pageIdx = 0; pageIdx < pages.length; pageIdx++) {
            int pageNumber = pageIdx + 1;
            String pageText = pages[pageIdx].trim();
            if (pageText.isEmpty()) {
                continue;
            }
            splitPage(pageText, pageNumber, result);
        }

        if (result.isEmpty()) {
            throw new IllegalArgumentException("Document content produced no non-blank chunks.");
        }
        return List.copyOf(result);
    }

    private void splitPage(String pageText, int pageNumber, List<DocumentIngestionService.Chunk> result) {
        int length = pageText.length();
        int start = 0;

        while (start < length) {
            int rawEnd = Math.min(start + maxChunkChars, length);
            int end = rawEnd;
            if (end < length) {
                end = avoidMidSurrogateEnd(pageText, start, end);
                int preferredBreak = findPreferredBreak(pageText, start, end);
                if (preferredBreak > start) {
                    end = preferredBreak;
                }
            }
            if (end <= start) {
                end = Math.min(start + (Character.isHighSurrogate(pageText.charAt(start)) && start + 1 < length ? 2 : 1), length);
            }

            String slice = pageText.substring(start, end).trim();
            if (!slice.isEmpty()) {
                if (result.size() >= maxChunks) {
                    throw new ChunkLimitExceededException(
                            "Document exceeds maximum chunk count (" + maxChunks + ", maxChunkChars=" + maxChunkChars + ").");
                }
                result.add(new DocumentIngestionService.Chunk(pageNumber, slice));
            }

            if (end >= length) {
                break;
            }

            int nextStart = overlapChars > 0 ? Math.max(start + 1, end - overlapChars) : end;
            nextStart = avoidMidSurrogateStart(pageText, nextStart, end);
            if (nextStart <= start) {
                nextStart = end;
            }
            start = nextStart;
        }
    }

    private static int findPreferredBreak(String text, int start, int end) {
        int minSearch = start + Math.max(1, (end - start) / 2);
        int paragraphBreak = text.lastIndexOf("\n\n", end);
        if (paragraphBreak >= minSearch) {
            return paragraphBreak;
        }
        int lineBreak = text.lastIndexOf('\n', end);
        if (lineBreak >= minSearch) {
            return lineBreak;
        }
        for (int i = end - 1; i >= minSearch; i--) {
            if (Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }
        return end;
    }

    private static int avoidMidSurrogateEnd(String text, int start, int end) {
        if (end > start && end < text.length()
                && Character.isHighSurrogate(text.charAt(end - 1))
                && Character.isLowSurrogate(text.charAt(end))) {
            return end - 1;
        }
        return end;
    }

    private static int avoidMidSurrogateStart(String text, int nextStart, int end) {
        if (nextStart > 0 && nextStart < end
                && Character.isLowSurrogate(text.charAt(nextStart))
                && Character.isHighSurrogate(text.charAt(nextStart - 1))) {
            return nextStart + 1;
        }
        return nextStart;
    }
}
