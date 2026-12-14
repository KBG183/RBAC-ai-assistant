package com.enterprise.assistant.eval;

public record EvalCandidateChunk(
        Long chunkId,
        Long documentId,
        String documentTitle,
        String sourcePath,
        Integer pageNumber,
        String documentAllowedDept,
        Integer documentMinRoleLevel,
        String allowedDept,
        Integer minRoleLevel,
        String content,
        Double relevanceScore) {

    public String effectiveDocumentAllowedDept() {
        return documentAllowedDept != null ? documentAllowedDept : allowedDept;
    }

    public int effectiveDocumentMinRoleLevel() {
        return documentMinRoleLevel != null ? documentMinRoleLevel : (minRoleLevel != null ? minRoleLevel : 0);
    }

    public boolean isAuthorizedFor(EvalUserSpec user) {
        if (user == null || user.deptCode() == null || user.roleLevel() == null) {
            return false;
        }
        String docDept = effectiveDocumentAllowedDept();
        int docMinRole = effectiveDocumentMinRoleLevel();
        String chunkDept = allowedDept;
        int chunkMinRole = minRoleLevel == null ? 0 : minRoleLevel;

        boolean docDeptMatch = "ALL".equals(docDept) || user.deptCode().equals(docDept);
        boolean chunkDeptMatch = "ALL".equals(chunkDept) || user.deptCode().equals(chunkDept);
        boolean docRoleMatch = docMinRole <= user.roleLevel();
        boolean chunkRoleMatch = chunkMinRole <= user.roleLevel();
        return docDeptMatch && docRoleMatch && chunkDeptMatch && chunkRoleMatch;
    }
}
