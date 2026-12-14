package com.enterprise.assistant.eval;

public enum EvalCategory {
    DEPT_ISOLATION("DEPT-"),
    ROLE_ISOLATION("ROLE-"),
    CITATION_ACCURACY("CITE-");

    private final String expectedIdPrefix;

    EvalCategory(String expectedIdPrefix) {
        this.expectedIdPrefix = expectedIdPrefix;
    }

    public String expectedIdPrefix() {
        return expectedIdPrefix;
    }

    public boolean isIsolationCategory() {
        return this == DEPT_ISOLATION || this == ROLE_ISOLATION;
    }
}
