package com.enterprise.assistant.approval;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Legacy logging-only action executor kept for non-Spring unit test usage.
 * Intentionally not registered as a Spring bean so {@link BusinessApprovalActionExecutor} is unambiguous.
 */
public class LoggingApprovalActionExecutor implements ApprovalActionExecutor {
    private static final Logger log = LoggerFactory.getLogger(LoggingApprovalActionExecutor.class);

    @Override
    public void execute(ApprovalRequest approvedRequest) {
        log.info("Executed approved HITL request id={}, actionType={}, requesterId={}, reviewerId={}",
                approvedRequest.id(),
                approvedRequest.actionType(),
                approvedRequest.requesterId(),
                approvedRequest.reviewerId());
    }
}
