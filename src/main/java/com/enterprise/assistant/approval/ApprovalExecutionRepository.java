package com.enterprise.assistant.approval;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Persistence repository for {@code approval_executions}.
 * Relies on {@code UNIQUE (approval_request_id)} to physically reject duplicate executions.
 */
@Repository
public class ApprovalExecutionRepository {
    public static final int MAX_DETAIL_LENGTH = 1000;

    private static final String COLUMNS = """
            id, approval_request_id, action_type, executor_name, status, detail, executed_at
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public ApprovalExecutionRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc is required");
    }

    public ApprovalExecution insertSucceeded(
            long approvalRequestId,
            String actionType,
            String executorName,
            String detail) {
        if (approvalRequestId <= 0) {
            throw new IllegalArgumentException("approvalRequestId must be positive.");
        }
        if (actionType == null || actionType.isBlank() || executorName == null || executorName.isBlank()) {
            throw new IllegalArgumentException("actionType and executorName are required.");
        }
        String safeDetail = truncateDetail(detail);
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("approvalRequestId", approvalRequestId)
                .addValue("actionType", actionType.trim())
                .addValue("executorName", executorName.trim())
                .addValue("status", "SUCCEEDED")
                .addValue("detail", safeDetail);
        return jdbc.queryForObject("""
                INSERT INTO approval_executions (approval_request_id, action_type, executor_name, status, detail)
                VALUES (:approvalRequestId, :actionType, :executorName, :status, :detail)
                RETURNING\s""" + COLUMNS,
                params,
                ApprovalExecutionRepository::mapRow);
    }

    public Optional<ApprovalExecution> findByApprovalRequestId(long approvalRequestId) {
        List<ApprovalExecution> rows = jdbc.query(
                "SELECT " + COLUMNS + " FROM approval_executions WHERE approval_request_id = :approvalRequestId",
                Map.of("approvalRequestId", approvalRequestId),
                ApprovalExecutionRepository::mapRow);
        return rows.stream().findFirst();
    }

    private static String truncateDetail(String detail) {
        if (detail == null) {
            return null;
        }
        String sanitized = detail.replaceAll("[\\x00-\\x1F\\x7F]", " ").trim();
        return sanitized.length() > MAX_DETAIL_LENGTH
                ? sanitized.substring(0, MAX_DETAIL_LENGTH)
                : sanitized;
    }

    private static ApprovalExecution mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new ApprovalExecution(
                rs.getLong("id"),
                rs.getLong("approval_request_id"),
                rs.getString("action_type"),
                rs.getString("executor_name"),
                rs.getString("status"),
                rs.getString("detail"),
                rs.getObject("executed_at", OffsetDateTime.class));
    }

    public record ApprovalExecution(
            long id,
            long approvalRequestId,
            String actionType,
            String executorName,
            String status,
            String detail,
            OffsetDateTime executedAt) {}
}
