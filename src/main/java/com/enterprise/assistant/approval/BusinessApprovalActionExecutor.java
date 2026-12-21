package com.enterprise.assistant.approval;

import com.enterprise.assistant.personal.PersonalWorkRepository;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Post-approval business action executor participating mandatorily in the approval transaction.
 * Records an idempotent {@code approval_executions} row and applies domain state changes atomically.
 */
@Service
public class BusinessApprovalActionExecutor implements ApprovalActionExecutor {
    public static final String EXECUTOR_NAME = "business-approval-action-executor";
    private static final Logger log = LoggerFactory.getLogger(BusinessApprovalActionExecutor.class);

    private final ApprovalExecutionRepository executionRepository;
    private final PersonalWorkRepository personalWorkRepository;

    public BusinessApprovalActionExecutor(
            ApprovalExecutionRepository executionRepository,
            PersonalWorkRepository personalWorkRepository) {
        this.executionRepository = Objects.requireNonNull(executionRepository, "executionRepository is required");
        this.personalWorkRepository = Objects.requireNonNull(personalWorkRepository, "personalWorkRepository is required");
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void execute(ApprovalRequest approvedRequest) {
        if (approvedRequest == null || approvedRequest.id() <= 0 || approvedRequest.requesterId() <= 0) {
            throw new IllegalArgumentException("Approved request with positive id and requesterId is required.");
        }
        if (approvedRequest.status() != ApprovalStatus.APPROVED) {
            throw new IllegalStateException("Approval request must be in APPROVED status before execution.");
        }
        String actionType = approvedRequest.actionType();
        if (!LeaveRequestPayloadValidator.ACTION_TYPE.equals(actionType)) {
            throw new UnsupportedOperationException("Unsupported approval actionType: " + actionType);
        }

        LeaveRequestPayload payload = LeaveRequestPayloadValidator.parseAndValidate(approvedRequest.payload());
        String detail = "leaveYear=" + payload.leaveYear() + ",days=" + payload.days();

        executionRepository.insertSucceeded(
                approvedRequest.id(),
                actionType,
                EXECUTOR_NAME,
                detail);

        personalWorkRepository.deductLeaveDays(
                        approvedRequest.requesterId(),
                        payload.leaveYear(),
                        payload.days())
                .orElseThrow(() -> new IllegalStateException(
                        "Insufficient leave balance for approval request " + approvedRequest.id() + "."));

        log.info("Executed approved HITL request id={}, actionType={}, executor={}",
                approvedRequest.id(), actionType, EXECUTOR_NAME);
    }
}
