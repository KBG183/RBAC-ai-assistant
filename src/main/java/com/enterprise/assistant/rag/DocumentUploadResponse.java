package com.enterprise.assistant.rag;

public record DocumentUploadResponse(
        long documentId,
        String title,
        String sourcePath,
        String allowedDept,
        int minRoleLevel,
        int chunkCount) {
}
