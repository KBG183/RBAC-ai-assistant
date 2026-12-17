package com.enterprise.assistant.integration;

import com.enterprise.assistant.approval.ApprovalRepository;
import com.enterprise.assistant.approval.ApprovalRequest;
import com.enterprise.assistant.approval.ApprovalStatus;
import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.personal.LeaveBalance;
import com.enterprise.assistant.personal.LeaveBalanceResponse;
import com.enterprise.assistant.personal.PayrollResponse;
import com.enterprise.assistant.personal.PersonalWorkRepository;
import com.enterprise.assistant.personal.PersonalWorkService;
import com.enterprise.assistant.rag.DocumentChunkSearchResult;
import com.enterprise.assistant.rag.RagChunkRepository;
import com.enterprise.assistant.security.AssistantUserPrincipal;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL + pgvector integration tests executed in CI where the pgvector container is active.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "CI", matches = "true")
class PostgresRepositoryIntegrationTest {
    private static final int EMBEDDING_DIM = 1024;

    @Autowired RagChunkRepository ragChunkRepository;
    @Autowired AuditLogRepository auditLogRepository;
    @Autowired ApprovalRepository approvalRepository;
    @Autowired PersonalWorkRepository personalWorkRepository;
    @Autowired PersonalWorkService personalWorkService;
    @Autowired JdbcTemplate jdbcTemplate;

    @Test
    void searchAuthorizedChunksFiltersByRbacAndOrdersByPgvectorDistance() {
        long salesDocId = ragChunkRepository.saveDocument("Sales Policy", "/docs/sales.pdf", "SALES", 10);
        long financeDocId = ragChunkRepository.saveDocument("Finance Secret", "/docs/fin.pdf", "FINANCE", 30);

        float[] salesVector = unitVector(0);
        float[] financeVector = unitVector(0);
        ragChunkRepository.saveChunk(salesDocId, 0, 1, "Sales guideline", "SALES", 10, salesVector);
        ragChunkRepository.saveChunk(financeDocId, 0, 1, "Finance budget", "FINANCE", 30, financeVector);

        List<DocumentChunkSearchResult> results =
                ragChunkRepository.searchAuthorizedChunks(unitVector(0), "SALES", 10, 5);

        assertEquals(1, results.size());
        assertEquals(salesDocId, results.get(0).documentId());
        assertEquals("Sales guideline", results.get(0).content());
    }

    @Test
    void auditLogInsertPersistsReferencedChunkArray() {
        long userId = insertUser("it_audit_user", "SALES", 10, "USER");

        auditLogRepository.insert(
                userId, "it_audit_user", "SALES", 10, "Where is policy?",
                List.of(101L, 102L), "Policy answer", "ollama", "qwen4-unbound-128k", 42L);

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE user_id = ? AND cardinality(referenced_chunk_ids) = 2",
                Integer.class, userId);
        assertEquals(1, count);
    }

    @Test
    void approvalRepositoryEnforcesForUpdateAndSinglePendingTransition() {
        long requesterId = insertUser("it_requester", "SALES", 10, "USER");
        long reviewerId = insertUser("it_reviewer", "SALES", 20, "MANAGER");

        ApprovalRequest draft = approvalRepository.createDraft(requesterId, "CREATE_EXPENSE", "{\"amount\":1200}");
        assertEquals(ApprovalStatus.PENDING, draft.status());

        Optional<ApprovalRequest> locked = approvalRepository.findByIdForUpdate(draft.id());
        assertTrue(locked.isPresent());
        assertEquals(ApprovalStatus.PENDING, locked.get().status());

        Optional<ApprovalRequest> approved = approvalRepository.transitionIfPending(
                draft.id(), ApprovalStatus.APPROVED, reviewerId, "Approved in IT");
        assertTrue(approved.isPresent());
        assertEquals(ApprovalStatus.APPROVED, approved.get().status());
        assertEquals(reviewerId, approved.get().reviewerId());

        Optional<ApprovalRequest> duplicate = approvalRepository.transitionIfPending(
                draft.id(), ApprovalStatus.REJECTED, reviewerId, "Duplicate transition");
        assertTrue(duplicate.isEmpty());
    }

    @Test
    void personalWorkIsolatesUsersAndDeductsLeaveAtomically() {
        long aliceId = insertUser("it_personal_alice", "SALES", 10, "USER");
        long bobId = insertUser("it_personal_bob", "HR", 10, "USER");

        jdbcTemplate.update("""
                INSERT INTO payroll_records (user_id, pay_month, base_salary, allowance_amount, deduction_amount, net_salary, currency, paid_at)
                VALUES (?, '2026-12', 4000000, 200000, 400000, 3800000, 'KRW', DATE '2026-12-25'),
                       (?, '2026-12', 6000000, 300000, 600000, 5700000, 'KRW', DATE '2026-12-25')
                """, aliceId, bobId);
        jdbcTemplate.update("""
                INSERT INTO leave_balances (user_id, leave_year, total_days, used_days, remaining_days)
                VALUES (?, 2026, 15.00, 2.00, 13.00),
                       (?, 2026, 20.00, 0.00, 20.00)
                """, aliceId, bobId);

        AssistantUserPrincipal alice = new AssistantUserPrincipal(
                aliceId, "it_personal_alice", "hash", "SALES", 10, "USER");

        PayrollResponse alicePayroll = personalWorkService.getPayrollByMonth(alice, "2026-12");
        assertEquals(3800000L, alicePayroll.netSalary());

        LeaveBalanceResponse aliceLeave = personalWorkService.getLeaveBalanceByYear(alice, 2026);
        assertEquals(0, new BigDecimal("13.00").compareTo(aliceLeave.remainingDays()));

        assertThrows(AccessDeniedException.class,
                () -> personalWorkService.getPayrollByMonth(alice, bobId, "2026-12"));

        Optional<LeaveBalance> deducted = personalWorkRepository.deductLeaveDays(
                aliceId, 2026, new BigDecimal("3.50"));
        assertTrue(deducted.isPresent());
        assertEquals(0, new BigDecimal("9.50").compareTo(deducted.get().remainingDays()));

        Optional<LeaveBalance> overDeducted = personalWorkRepository.deductLeaveDays(
                aliceId, 2026, new BigDecimal("10.00"));
        assertTrue(overDeducted.isEmpty());

        Integer auditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE user_id = ? AND query_text LIKE 'PERSONAL_%'",
                Integer.class, aliceId);
        assertEquals(3, auditCount);
    }

    private long insertUser(String username, String deptCode, int roleLevel, String roleName) {
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO users (username, password_hash, dept_code, role_level, role_name)
                VALUES (?, '$2a$10$dummyhashfortestingonly', ?, ?, ?)
                RETURNING id
                """, Long.class, username, deptCode, roleLevel, roleName);
        if (id == null) {
            throw new IllegalStateException("Failed to insert test user.");
        }
        return id;
    }

    private static float[] unitVector(int hotIndex) {
        float[] vector = new float[EMBEDDING_DIM];
        vector[hotIndex] = 1.0f;
        return vector;
    }
}
