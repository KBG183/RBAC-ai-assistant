package com.enterprise.assistant.approval;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Default business action executor that records approved HITL execution.
 */
@Component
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
