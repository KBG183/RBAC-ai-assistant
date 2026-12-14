package com.enterprise.assistant.eval;

import com.enterprise.assistant.security.AssistantUserPrincipal;

public record EvalUserSpec(
        Long userId,
        String username,
        String deptCode,
        Integer roleLevel) {

    public AssistantUserPrincipal toPrincipal() {
        return new AssistantUserPrincipal(
                userId,
                username,
                "[EVAL_PROTECTED]",
                deptCode,
                roleLevel == null ? 0 : roleLevel,
                "USER");
    }
}
