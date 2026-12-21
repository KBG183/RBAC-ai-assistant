package com.enterprise.assistant.integration;

import com.enterprise.assistant.approval.ApprovalActionExecutor;
import com.enterprise.assistant.approval.ApprovalRepository;
import com.enterprise.assistant.approval.ApprovalRequest;
import com.enterprise.assistant.approval.ApprovalStatus;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Verifies real PostgreSQL FOR UPDATE pessimistic locking and HTTP 200/409
 * conflict semantics under concurrent approval transitions.
 */
@Tag("db")
@SpringBootTest
@AutoConfigureMockMvc
@EnabledIf("shouldRunConcurrencyTests")
class ApprovalConcurrencyIntegrationTest {

    static boolean shouldRunConcurrencyTests() {
        return "true".equalsIgnoreCase(System.getenv("RUN_CONCURRENCY_TESTS"))
                || "true".equalsIgnoreCase(System.getenv("CI"));
    }

    @Autowired MockMvc mockMvc;
    @Autowired ApprovalRepository approvalRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired TransactionTemplate transactionTemplate;
    @MockitoSpyBean ApprovalActionExecutor actionExecutor;

    private final List<Long> createdUserIds = new ArrayList<>();
    private final List<Long> createdApprovalIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        Mockito.clearInvocations(actionExecutor);
        transactionTemplate.executeWithoutResult(status -> {
            for (Long approvalId : createdApprovalIds) {
                jdbcTemplate.update("DELETE FROM approval_executions WHERE approval_request_id = ?", approvalId);
                jdbcTemplate.update("DELETE FROM approval_requests WHERE id = ?", approvalId);
            }
            for (Long userId : createdUserIds) {
                jdbcTemplate.update("DELETE FROM leave_balances WHERE user_id = ?", userId);
                jdbcTemplate.update("DELETE FROM audit_logs WHERE user_id = ?", userId);
                jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
            }
        });
        createdApprovalIds.clear();
        createdUserIds.clear();
    }

    @Test
    void concurrentApproveReturnsOne200AndOne409WithSingleExecutionAndAudit() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String reviewerUsername = "conc_rev_" + suffix;
        String rawSecret = "test-secret-" + suffix;

        long[] ids = createCommittedDraft("conc_req_" + suffix, reviewerUsername, rawSecret);
        long requesterId = ids[0];
        long reviewerId = ids[1];
        long draftId = ids[2];

        List<Integer> statuses = executeConcurrently(
                () -> callTransition(draftId, "approve", reviewerUsername, rawSecret, "{\"comment\":\"first\"}"),
                () -> callTransition(draftId, "approve", reviewerUsername, rawSecret, "{\"comment\":\"second\"}")
        );

        assertEquals(1, statuses.stream().filter(s -> s == 200).count(), "Expected exactly one 200 OK: " + statuses);
        assertEquals(1, statuses.stream().filter(s -> s == 409).count(), "Expected exactly one 409 Conflict: " + statuses);

        ApprovalRequest persisted = approvalRepository.findById(draftId).orElseThrow();
        assertEquals(ApprovalStatus.APPROVED, persisted.status());
        assertEquals(reviewerId, persisted.reviewerId());

        Integer auditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE user_id = ? AND query_text = ? AND response_text = ?",
                Integer.class,
                reviewerId,
                "HITL_APPROVED:LEAVE_REQUEST",
                "id=" + draftId + ",status=APPROVED");
        assertEquals(1, auditCount);

        BigDecimal remaining = jdbcTemplate.queryForObject(
                "SELECT remaining_days FROM leave_balances WHERE user_id = ? AND leave_year = 2026",
                BigDecimal.class, requesterId);
        assertEquals(0, new BigDecimal("8.00").compareTo(remaining));

        Integer execCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM approval_executions WHERE approval_request_id = ? AND status = 'SUCCEEDED'",
                Integer.class, draftId);
        assertEquals(1, execCount);

        verify(actionExecutor, times(1)).execute(any());
    }

    @Test
    void concurrentApproveAndRejectAllowsSingleWinnerAndConsistentAudit() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String reviewerUsername = "conc_mix_" + suffix;
        String rawSecret = "test-secret-" + suffix;

        long[] ids = createCommittedDraft("conc_mix_req_" + suffix, reviewerUsername, rawSecret);
        long reviewerId = ids[1];
        long draftId = ids[2];

        List<Integer> statuses = executeConcurrently(
                () -> callTransition(draftId, "approve", reviewerUsername, rawSecret, "{\"comment\":\"approve\"}"),
                () -> callTransition(draftId, "reject", reviewerUsername, rawSecret, "{\"comment\":\"reject\"}")
        );

        assertEquals(1, statuses.stream().filter(s -> s == 200).count(), "Expected exactly one 200 OK: " + statuses);
        assertEquals(1, statuses.stream().filter(s -> s == 409).count(), "Expected exactly one 409 Conflict: " + statuses);

        ApprovalRequest persisted = approvalRepository.findById(draftId).orElseThrow();
        assertTrue(persisted.status() == ApprovalStatus.APPROVED || persisted.status() == ApprovalStatus.REJECTED);
        assertEquals(reviewerId, persisted.reviewerId());

        String expectedAction = "HITL_" + persisted.status().name() + ":LEAVE_REQUEST";
        String expectedResult = "id=" + draftId + ",status=" + persisted.status().name();
        Integer winnerAuditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE user_id = ? AND query_text = ? AND response_text = ?",
                Integer.class, reviewerId, expectedAction, expectedResult);
        assertEquals(1, winnerAuditCount);

        Integer totalTransitionAudits = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE user_id = ? AND response_text LIKE ?",
                Integer.class, reviewerId, "id=" + draftId + ",%");
        assertEquals(1, totalTransitionAudits);

        int expectedExecutions = persisted.status() == ApprovalStatus.APPROVED ? 1 : 0;
        verify(actionExecutor, times(expectedExecutions)).execute(any());
    }

    @Test
    void leaveRequestApprovalRollsBackOnInsufficientBalanceAndPreventsOverdraftConcurrently() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String reviewerUsername = "leave_rev_" + suffix;
        String rawSecret = "test-secret-" + suffix;
        String encoded = new BCryptPasswordEncoder().encode(rawSecret);

        long[] ids = transactionTemplate.execute(status -> {
            Long requesterId = jdbcTemplate.queryForObject("""
                    INSERT INTO users (username, password_hash, dept_code, role_level, role_name)
                    VALUES (?, ?, 'SALES', 10, 'USER')
                    RETURNING id
                    """, Long.class, "leave_req_" + suffix, encoded);
            Long reviewerId = jdbcTemplate.queryForObject("""
                    INSERT INTO users (username, password_hash, dept_code, role_level, role_name)
                    VALUES (?, ?, 'SALES', 30, 'MANAGER')
                    RETURNING id
                    """, Long.class, reviewerUsername, encoded);
            createdUserIds.add(requesterId);
            createdUserIds.add(reviewerId);

            jdbcTemplate.update("""
                    INSERT INTO leave_balances (user_id, leave_year, total_days, used_days, remaining_days)
                    VALUES (?, 2026, 3.00, 0.00, 3.00)
                    """, requesterId);

            ApprovalRequest draft1 = approvalRepository.createDraft(
                    requesterId, "LEAVE_REQUEST", "{\"leaveYear\":2026,\"days\":2.00,\"reason\":\"Trip 1\"}");
            ApprovalRequest draft2 = approvalRepository.createDraft(
                    requesterId, "LEAVE_REQUEST", "{\"leaveYear\":2026,\"days\":2.00,\"reason\":\"Trip 2\"}");
            createdApprovalIds.add(draft1.id());
            createdApprovalIds.add(draft2.id());
            return new long[]{requesterId, reviewerId, draft1.id(), draft2.id()};
        });

        long requesterId = ids[0];
        long reviewerId = ids[1];
        long draft1Id = ids[2];
        long draft2Id = ids[3];

        List<Integer> statuses = executeConcurrently(
                () -> callTransition(draft1Id, "approve", reviewerUsername, rawSecret, "{\"comment\":\"approve 1\"}"),
                () -> callTransition(draft2Id, "approve", reviewerUsername, rawSecret, "{\"comment\":\"approve 2\"}")
        );

        assertEquals(1, statuses.stream().filter(s -> s == 200).count(), "Expected exactly one 200 OK: " + statuses);
        assertEquals(1, statuses.stream().filter(s -> s == 409).count(), "Expected exactly one 409 Conflict: " + statuses);

        ApprovalRequest r1 = approvalRepository.findById(draft1Id).orElseThrow();
        ApprovalRequest r2 = approvalRepository.findById(draft2Id).orElseThrow();
        long winnerId = r1.status() == ApprovalStatus.APPROVED ? draft1Id : draft2Id;
        long loserId = r1.status() == ApprovalStatus.APPROVED ? draft2Id : draft1Id;
        assertEquals(ApprovalStatus.APPROVED, approvalRepository.findById(winnerId).orElseThrow().status());
        assertEquals(ApprovalStatus.PENDING, approvalRepository.findById(loserId).orElseThrow().status());

        BigDecimal remaining = jdbcTemplate.queryForObject(
                "SELECT remaining_days FROM leave_balances WHERE user_id = ? AND leave_year = 2026",
                BigDecimal.class, requesterId);
        assertEquals(0, new BigDecimal("1.00").compareTo(remaining));

        Integer winnerExecCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM approval_executions WHERE approval_request_id = ? AND status = 'SUCCEEDED'",
                Integer.class, winnerId);
        Integer loserExecCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM approval_executions WHERE approval_request_id = ?",
                Integer.class, loserId);
        assertEquals(1, winnerExecCount);
        assertEquals(0, loserExecCount);

        Integer failureAuditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE user_id = ? AND query_text = ?",
                Integer.class, reviewerId, "HITL_APPROVED_FAILED:id=" + loserId);
        assertEquals(1, failureAuditCount);
    }

    private long[] createCommittedDraft(String requesterUsername, String reviewerUsername, String rawSecret) {
        String encoded = new BCryptPasswordEncoder().encode(rawSecret);
        return transactionTemplate.execute(status -> {
            Long requesterId = jdbcTemplate.queryForObject("""
                    INSERT INTO users (username, password_hash, dept_code, role_level, role_name)
                    VALUES (?, ?, 'SALES', 10, 'USER')
                    RETURNING id
                    """, Long.class, requesterUsername, encoded);
            Long reviewerId = jdbcTemplate.queryForObject("""
                    INSERT INTO users (username, password_hash, dept_code, role_level, role_name)
                    VALUES (?, ?, 'SALES', 30, 'MANAGER')
                    RETURNING id
                    """, Long.class, reviewerUsername, encoded);
            if (requesterId == null || reviewerId == null) {
                throw new IllegalStateException("Failed to insert test users.");
            }
            createdUserIds.add(requesterId);
            createdUserIds.add(reviewerId);

            jdbcTemplate.update("""
                    INSERT INTO leave_balances (user_id, leave_year, total_days, used_days, remaining_days)
                    VALUES (?, 2026, 10.00, 0.00, 10.00)
                    """, requesterId);

            ApprovalRequest draft = approvalRepository.createDraft(
                    requesterId, "LEAVE_REQUEST", "{\"leaveYear\":2026,\"days\":2.00,\"reason\":\"Test\"}");
            createdApprovalIds.add(draft.id());
            return new long[]{requesterId, reviewerId, draft.id()};
        });
    }

    private int callTransition(long draftId, String action, String username, String password, String body)
            throws Exception {
        return mockMvc.perform(post("/api/approvals/{id}/{action}", draftId, action)
                        .with(httpBasic(username, password))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn()
                .getResponse()
                .getStatus();
    }

    private List<Integer> executeConcurrently(Callable<Integer> task1, Callable<Integer> task2) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Integer> f1 = pool.submit(() -> {
                ready.countDown();
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return task1.call();
            });
            Future<Integer> f2 = pool.submit(() -> {
                ready.countDown();
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return task2.call();
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            return List.of(f1.get(15, TimeUnit.SECONDS), f2.get(15, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }
}
