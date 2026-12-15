package com.enterprise.assistant.integration;

import com.enterprise.assistant.approval.ApprovalActionExecutor;
import com.enterprise.assistant.approval.ApprovalRepository;
import com.enterprise.assistant.approval.ApprovalRequest;
import com.enterprise.assistant.approval.ApprovalStatus;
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
        Mockito.reset(actionExecutor);
        transactionTemplate.executeWithoutResult(status -> {
            for (Long approvalId : createdApprovalIds) {
                jdbcTemplate.update("DELETE FROM approval_requests WHERE id = ?", approvalId);
            }
            for (Long userId : createdUserIds) {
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
                "HITL_APPROVED:CREATE_EXPENSE",
                "id=" + draftId + ",status=APPROVED");
        assertEquals(1, auditCount);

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

        String expectedAction = "HITL_" + persisted.status().name() + ":CREATE_EXPENSE";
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

            ApprovalRequest draft = approvalRepository.createDraft(
                    requesterId, "CREATE_EXPENSE", "{\"amount\":500}");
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
