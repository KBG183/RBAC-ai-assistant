package com.enterprise.assistant.approval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.enterprise.assistant.ai.AiProperties;
import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.personal.LeaveBalance;
import com.enterprise.assistant.personal.PersonalWorkRepository;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

@ExtendWith(MockitoExtension.class)
class BusinessApprovalActionExecutorTest {
    @Mock ApprovalExecutionRepository executionRepository;
    @Mock PersonalWorkRepository personalWorkRepository;
    @Mock ApprovalRepository approvalRepository;
    @Mock AuditLogRepository auditLogs;
    @Mock ApprovalFailureAuditService failureAuditService;

    BusinessApprovalActionExecutor executor;

    @BeforeEach
    void setUp() {
        executor = new BusinessApprovalActionExecutor(executionRepository, personalWorkRepository);
    }

    @Test
    void executesLeaveRequestAndDeductsRequesterBalance() {
        var approved = new ApprovalRequest(
                42L, 11L, "LEAVE_REQUEST", "{\"leaveYear\":2026,\"days\":2.5,\"reason\":\"Trip\"}",
                ApprovalStatus.APPROVED, 22L, "ok", OffsetDateTime.now(), OffsetDateTime.now());
        when(personalWorkRepository.deductLeaveDays(11L, 2026, new BigDecimal("2.50")))
                .thenReturn(Optional.of(new LeaveBalance(
                        1L, 11L, 2026, new BigDecimal("15.00"), new BigDecimal("4.50"),
                        new BigDecimal("10.50"), OffsetDateTime.now())));

        executor.execute(approved);

        verify(executionRepository).insertSucceeded(
                42L,
                "LEAVE_REQUEST",
                BusinessApprovalActionExecutor.EXECUTOR_NAME,
                "leaveYear=2026,days=2.50");
        verify(personalWorkRepository).deductLeaveDays(11L, 2026, new BigDecimal("2.50"));
    }

    @Test
    void throwsOnInsufficientLeaveBalanceSoTransactionRollsBack() {
        var approved = new ApprovalRequest(
                43L, 11L, "LEAVE_REQUEST", "{\"leaveYear\":2026,\"days\":10}",
                ApprovalStatus.APPROVED, 22L, "ok", OffsetDateTime.now(), OffsetDateTime.now());
        when(personalWorkRepository.deductLeaveDays(11L, 2026, new BigDecimal("10.00")))
                .thenReturn(Optional.empty());

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> executor.execute(approved));
        assertEquals("Insufficient leave balance for approval request 43.", ex.getMessage());
    }

    @Test
    void propagatesDuplicateExecutionFailureWithoutDeductingLeave() {
        var approved = new ApprovalRequest(
                44L, 11L, "LEAVE_REQUEST", "{\"leaveYear\":2026,\"days\":1}",
                ApprovalStatus.APPROVED, 22L, "ok", OffsetDateTime.now(), OffsetDateTime.now());
        doThrow(new DuplicateKeyException("duplicate approval_request_id"))
                .when(executionRepository)
                .insertSucceeded(44L, "LEAVE_REQUEST", BusinessApprovalActionExecutor.EXECUTOR_NAME, "leaveYear=2026,days=1.00");

        assertThrows(DuplicateKeyException.class, () -> executor.execute(approved));
        verifyNoInteractions(personalWorkRepository);
    }

    @Test
    void rejectsUnsupportedActionType() {
        var approved = new ApprovalRequest(
                45L, 11L, "UNKNOWN_ACTION", "{}",
                ApprovalStatus.APPROVED, 22L, "ok", OffsetDateTime.now(), OffsetDateTime.now());

        assertThrows(UnsupportedOperationException.class, () -> executor.execute(approved));
        verifyNoInteractions(executionRepository, personalWorkRepository);
    }

    @Test
    void approvalServiceRecordsFailureAuditWhenExecutorThrows() {
        var properties = new AiProperties(
                "openai-compatible", "http://localhost:11434/v1", "test-key", "policy-model", "bge-m3", 1024);
        TransactionOperations immediateTx = new TransactionOperations() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                return action.doInTransaction(mock(TransactionStatus.class));
            }
        };
        var service = new ApprovalService(
                approvalRepository, executor, auditLogs, properties, immediateTx, failureAuditService);

        var manager = new AssistantUserPrincipal(22L, "carol", "hash", "SALES", 20, "MANAGER");
        var pending = new ApprovalRequest(
                46L, 11L, "LEAVE_REQUEST", "{\"leaveYear\":2026,\"days\":10}",
                ApprovalStatus.PENDING, null, null, OffsetDateTime.now(), null);
        var approved = new ApprovalRequest(
                46L, 11L, "LEAVE_REQUEST", "{\"leaveYear\":2026,\"days\":10}",
                ApprovalStatus.APPROVED, 22L, "ok", OffsetDateTime.now(), OffsetDateTime.now());
        when(approvalRepository.findByIdForUpdate(46L)).thenReturn(Optional.of(pending));
        when(approvalRepository.findRequesterDeptCode(11L)).thenReturn(Optional.of("SALES"));
        when(approvalRepository.transitionIfPending(46L, ApprovalStatus.APPROVED, 22L, "ok"))
                .thenReturn(Optional.of(approved));
        when(personalWorkRepository.deductLeaveDays(11L, 2026, new BigDecimal("10.00")))
                .thenReturn(Optional.empty());

        assertThrows(IllegalStateException.class,
                () -> service.approve(46L, new ApprovalDecisionRequest("ok"), manager));
        verify(failureAuditService).recordFailure(
                org.mockito.ArgumentMatchers.eq(manager),
                org.mockito.ArgumentMatchers.eq(46L),
                org.mockito.ArgumentMatchers.eq(ApprovalStatus.APPROVED),
                org.mockito.ArgumentMatchers.eq("IllegalStateException"),
                org.mockito.ArgumentMatchers.longThat(ms -> ms >= 0));
    }
}
