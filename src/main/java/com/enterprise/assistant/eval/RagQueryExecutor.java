package com.enterprise.assistant.eval;

import com.enterprise.assistant.rag.RagQueryRequest;
import com.enterprise.assistant.rag.RagQueryResponse;
import com.enterprise.assistant.security.AssistantUserPrincipal;

@FunctionalInterface
public interface RagQueryExecutor {
    RagQueryResponse execute(RagQueryRequest request, AssistantUserPrincipal principal, EvalDatasetCase evalCase);
}
