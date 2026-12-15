package com.enterprise.assistant.approval;

import com.enterprise.assistant.ai.AiProperties;
import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.longThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ApprovalServiceTest {
    @Mock ApprovalRepository repository;
    @Mock ApprovalActionExecutor executor;
    @Mock AuditLogRepository auditLogs;

    ApprovalService service;

    @BeforeEach
    void setUp() {
        var properties = new AiProperties(
                "openai-compatible", "http://localhost:11434/v1", "test-key", "policy-model", "bge-m3", 1024);
        TransactionOperations immediateTx = new TransactionOperations() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                return action.doInTransaction(mock(TransactionStatus.class));
            }
        };
        service = new ApprovalService(repository, executor, auditLogs, properties, immediateTx);
    }

    @Test
    void createsPendingDraftAndRecordsAuditLog() {
        var requester = new AssistantUserPrincipal(11L, "alice", "hash", "SALES", 10, "USER");
        var request = new CreateApprovalDraftRequest("CREATE_EXPENSE", "{\"amount\":1200}");
        var created = new ApprovalRequest(
                100L, 11L, "CREATE_EXPENSE", "{\"amount\":1200}", ApprovalStatus.PENDING,
                null, null, OffsetDateTime.now(), null);
        when(repository.createDraft(11L, "CREATE_EXPENSE", "{\"amount\":1200}")).thenReturn(created);

        ApprovalRequest result = service.createDraft(request, requester);

        assertEquals(ApprovalStatus.PENDING, result.status());
        assertEquals(11L, result.requesterId());
        verifyNoInteractions(executor);
        verify(auditLogs).insert(
                eq(11L), eq("alice"), eq("SALES"), eq(10),
                eq("HITL_DRAFT:CREATE_EXPENSE"), eq(List.of()),
                eq("id=100,status=PENDING"),
                eq("openai-compatible"), eq("policy-model"), longThat(ms -> ms >= 0));
    }

    @Test
    void rejectsNonJsonDraftPayload() {
        var requester = new AssistantUserPrincipal(11L, "alice", "hash", "SALES", 10, "USER");
        var request = new CreateApprovalDraftRequest("CREATE_EXPENSE", "not-json");

        assertThrows(IllegalArgumentException.class, () -> service.createDraft(request, requester));
        verifyNoInteractions(repository, executor, auditLogs);
    }

    @Test
    void rejectsUnauthorizedRoleLevelOnApprove() {
        var lowRoleUser = new AssistantUserPrincipal(22L, "bob", "hash", "SALES", 10, "USER");

        assertThrows(AccessDeniedException.class,
                () -> service.approve(100L, new ApprovalDecisionRequest("ok"), lowRoleUser));
        verifyNoInteractions(repository, executor, auditLogs);
    }

    @Test
    void rejectsSelfApprovalByRequester() {
        var managerRequester = new AssistantUserPrincipal(11L, "alice", "hash", "SALES", 20, "MANAGER");
        var pending = new ApprovalRequest(
                100L, 11L, "CREATE_EXPENSE", "{\"amount\":1200}", ApprovalStatus.PENDING,
                null, null, OffsetDateTime.now(), null);
        when(repository.findByIdForUpdate(100L)).thenReturn(Optional.of(pending));

        assertThrows(AccessDeniedException.class,
                () -> service.approve(100L, new ApprovalDecisionRequest("self"), managerRequester));
        verifyNoInteractions(executor, auditLogs);
    }

    @Test
    void rejectsDuplicateOrNonPendingTransition() {
        var manager = new AssistantUserPrincipal(22L, "carol", "hash", "SALES", 20, "MANAGER");
        var alreadyApproved = new ApprovalRequest(
                100L, 11L, "CREATE_EXPENSE", "{\"amount\":1200}", ApprovalStatus.APPROVED,
                33L, "done", OffsetDateTime.now(), OffsetDateTime.now());
        when(repository.findByIdForUpdate(100L)).thenReturn(Optional.of(alreadyApproved));
        when(repository.findRequesterDeptCode(11L)).thenReturn(Optional.of("SALES"));

        assertThrows(IllegalStateException.class,
                () -> service.approve(100L, new ApprovalDecisionRequest("again"), manager));
        verifyNoInteractions(executor, auditLogs);
    }

    @Test
    void approvesPendingRequestExecutesActionAndAudits() {
        var manager = new AssistantUserPrincipal(22L, "carol", "hash", "SALES", 20, "MANAGER");
        var pending = new ApprovalRequest(
                100L, 11L, "CREATE_EXPENSE", "{\"amount\":1200}", ApprovalStatus.PENDING,
                null, null, OffsetDateTime.now(), null);
        var approved = new ApprovalRequest(
                100L, 11L, "CREATE_EXPENSE", "{\"amount\":1200}", ApprovalStatus.APPROVED,
                22L, "Verified", OffsetDateTime.now(), OffsetDateTime.now());
        when(repository.findByIdForUpdate(100L)).thenReturn(Optional.of(pending));
        when(repository.findRequesterDeptCode(11L)).thenReturn(Optional.of("SALES"));
        when(repository.transitionIfPending(100L, ApprovalStatus.APPROVED, 22L, "Verified"))
                .thenReturn(Optional.of(approved));

        ApprovalRequest result = service.approve(100L, new ApprovalDecisionRequest("Verified"), manager);

        assertEquals(ApprovalStatus.APPROVED, result.status());
        assertEquals(22L, result.reviewerId());
        verify(executor).execute(approved);
        verify(auditLogs).insert(
                eq(22L), eq("carol"), eq("SALES"), eq(20),
                eq("HITL_APPROVED:CREATE_EXPENSE"), eq(List.of()),
                eq("id=100,status=APPROVED"),
                eq("openai-compatible"), eq("policy-model"), longThat(ms -> ms >= 0));
    }

    @Test
    void rejectsPendingRequestWithoutExecutingAction() {
        var manager = new AssistantUserPrincipal(22L, "carol", "hash", "SALES", 20, "MANAGER");
        var pending = new ApprovalRequest(
                100L, 11L, "CREATE_EXPENSE", "{\"amount\":1200}", ApprovalStatus.PENDING,
                null, null, OffsetDateTime.now(), null);
        var rejected = new ApprovalRequest(
                100L, 11L, "CREATE_EXPENSE", "{\"amount\":1200}", ApprovalStatus.REJECTED,
                22L, "Out of policy", OffsetDateTime.now(), OffsetDateTime.now());
        when(repository.findByIdForUpdate(100L)).thenReturn(Optional.of(pending));
        when(repository.findRequesterDeptCode(11L)).thenReturn(Optional.of("SALES"));
        when(repository.transitionIfPending(100L, ApprovalStatus.REJECTED, 22L, "Out of policy"))
                .thenReturn(Optional.of(rejected));

        ApprovalRequest result = service.reject(100L, new ApprovalDecisionRequest("Out of policy"), manager);

        assertEquals(ApprovalStatus.REJECTED, result.status());
        verifyNoInteractions(executor);
        verify(auditLogs).insert(
                eq(22L), eq("carol"), eq("SALES"), eq(20),
                eq("HITL_REJECTED:CREATE_EXPENSE"), eq(List.of()),
                eq("id=100,status=REJECTED"),
                eq("openai-compatible"), eq("policy-model"), anyLong());
    }

    @Test
    void deniesViewingAnotherUsersRequestForLowRoleLevel() {
        var otherUser = new AssistantUserPrincipal(99L, "dave", "hash", "SALES", 10, "USER");
        var pending = new ApprovalRequest(
                100L, 11L, "CREATE_EXPENSE", "{\"amount\":1200}", ApprovalStatus.PENDING,
                null, null, OffsetDateTime.now(), null);
        when(repository.findById(100L)).thenReturn(Optional.of(pending));

        assertThrows(AccessDeniedException.class, () -> service.getById(100L, otherUser));
    }

    @Test
    void rejectsCrossDepartmentApprovalByDepartmentManager() {
        var hrManager = new AssistantUserPrincipal(44L, "hr_mgr", "hash", "HR", 20, "MANAGER");
        var pending = new ApprovalRequest(
                100L, 11L, "CREATE_EXPENSE", "{\"amount\":1200}", ApprovalStatus.PENDING,
                null, null, OffsetDateTime.now(), null);
        when(repository.findByIdForUpdate(100L)).thenReturn(Optional.of(pending));
        when(repository.findRequesterDeptCode(11L)).thenReturn(Optional.of("SALES"));

        assertThrows(AccessDeniedException.class,
                () -> service.approve(100L, new ApprovalDecisionRequest("cross-dept"), hrManager));
        verifyNoInteractions(executor, auditLogs);
    }

    @Test
    void rejectsCrossDepartmentViewByDepartmentManager() {
        var hrManager = new AssistantUserPrincipal(44L, "hr_mgr", "hash", "HR", 20, "MANAGER");
        var pending = new ApprovalRequest(
                100L, 11L, "CREATE_EXPENSE", "{\"amount\":1200}", ApprovalStatus.PENDING,
                null, null, OffsetDateTime.now(), null);
        when(repository.findById(100L)).thenReturn(Optional.of(pending));
        when(repository.findRequesterDeptCode(11L)).thenReturn(Optional.of("SALES"));

        assertThrows(AccessDeniedException.class, () -> service.getById(100L, hrManager));
    }

    @Test
    void allowsExecutiveCrossDepartmentApproval() {
        var executive = new AssistantUserPrincipal(55L, "exec", "hash", "EXEC", 30, "EXECUTIVE");
        var pending = new ApprovalRequest(
                100L, 11L, "CREATE_EXPENSE", "{\"amount\":1200}", ApprovalStatus.PENDING,
                null, null, OffsetDateTime.now(), null);
        var approved = new ApprovalRequest(
                100L, 11L, "CREATE_EXPENSE", "{\"amount\":1200}", ApprovalStatus.APPROVED,
                55L, "Approved by exec", OffsetDateTime.now(), OffsetDateTime.now());
        when(repository.findByIdForUpdate(100L)).thenReturn(Optional.of(pending));
        when(repository.transitionIfPending(100L, ApprovalStatus.APPROVED, 55L, "Approved by exec"))
                .thenReturn(Optional.of(approved));

        ApprovalRequest result = service.approve(100L, new ApprovalDecisionRequest("Approved by exec"), executive);
        assertEquals(ApprovalStatus.APPROVED, result.status());
    }
}
