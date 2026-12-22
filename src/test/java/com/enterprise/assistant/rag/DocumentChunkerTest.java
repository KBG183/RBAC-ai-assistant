package com.enterprise.assistant.rag;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocumentChunkerTest {

    @Test
    void rejectsInvalidConstructorArguments() {
        assertThrows(IllegalArgumentException.class, () -> new DocumentChunker(0, 0, 10));
        assertThrows(IllegalArgumentException.class, () -> new DocumentChunker(100, -1, 10));
        assertThrows(IllegalArgumentException.class, () -> new DocumentChunker(100, 100, 10));
        assertThrows(IllegalArgumentException.class, () -> new DocumentChunker(100, 10, 0));
    }

    @Test
    void splitsMultiPageTextUsingFormFeedAndPreservesPageNumbers() {
        DocumentChunker chunker = new DocumentChunker(800, 100, 10);
        List<DocumentIngestionService.Chunk> chunks = chunker.chunk("Page one text.\f\n  \fPage three text.");

        assertEquals(2, chunks.size());
        assertEquals(1, chunks.get(0).pageNumber());
        assertEquals("Page one text.", chunks.get(0).content());
        assertEquals(3, chunks.get(1).pageNumber());
        assertEquals("Page three text.", chunks.get(1).content());
    }

    @Test
    void splitsLongSinglePageTextWithoutFormFeedAndAppliesOverlap() {
        DocumentChunker chunker = new DocumentChunker(20, 5, 20);
        String text = "word ".repeat(15).trim();
        List<DocumentIngestionService.Chunk> chunks = chunker.chunk(text);

        assertTrue(chunks.size() > 1);
        for (DocumentIngestionService.Chunk chunk : chunks) {
            assertEquals(1, chunk.pageNumber());
            assertFalse(chunk.content().isBlank());
            assertTrue(chunk.content().length() <= 20);
        }

        // Verify deterministic character overlap (suffix == prefix) on contiguous text.
        DocumentChunker contiguousChunker = new DocumentChunker(10, 4, 10);
        List<DocumentIngestionService.Chunk> contiguous = contiguousChunker.chunk("0123456789ABCDEFGH");
        assertTrue(contiguous.size() >= 2);
        String first = contiguous.get(0).content();
        String second = contiguous.get(1).content();
        assertEquals(first.substring(first.length() - 4), second.substring(0, 4));
    }

    @Test
    void preservesUnicodeSurrogatePairsAndMakesForwardProgress() {
        DocumentChunker chunker = new DocumentChunker(5, 1, 50);
        String text = "\uD83D\uDE00".repeat(10); // 10 emoji = 20 UTF-16 code units
        List<DocumentIngestionService.Chunk> chunks = chunker.chunk(text);

        assertTrue(chunks.size() >= 4);
        for (DocumentIngestionService.Chunk chunk : chunks) {
            String content = chunk.content();
            for (int i = 0; i < content.length(); i++) {
                char c = content.charAt(i);
                if (Character.isHighSurrogate(c)) {
                    assertTrue(i + 1 < content.length() && Character.isLowSurrogate(content.charAt(i + 1)),
                            "Unpaired high surrogate detected");
                    i++;
                } else {
                    assertFalse(Character.isLowSurrogate(c), "Unpaired low surrogate detected");
                }
            }
        }
    }

    @Test
    void rejectsBlankContentAndChunkLimitOverflow() {
        DocumentChunker chunker = new DocumentChunker(10, 0, 2);
        assertThrows(IllegalArgumentException.class, () -> chunker.chunk("   \n\f  "));
        assertThrows(IllegalArgumentException.class, () -> chunker.chunk("a".repeat(35)));
    }
}
