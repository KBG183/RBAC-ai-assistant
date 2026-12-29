package com.enterprise.assistant.approval;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Persistence repository for {@code approval_requests} with pessimistic row locking.
 */
@Repository
public class ApprovalRepository {
    private static final String COLUMNS = """
            id, requester_id, action_type, payload::text AS payload, status,
            reviewer_id, review_comment, created_at, reviewed_at
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public ApprovalRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public ApprovalRequest createDraft(long requesterId, String actionType, String payloadJson) {
        return jdbc.queryForObject("""
                INSERT INTO approval_requests (requester_id, action_type, payload, status)
                VALUES (:requesterId, :actionType, CAST(:payload AS jsonb), 'PENDING')
                RETURNING\s""" + COLUMNS,
                Map.of(
                        "requesterId", requesterId,
                        "actionType", actionType,
                        "payload", payloadJson),
                ApprovalRepository::mapRow);
    }

    public Optional<ApprovalRequest> findById(long id) {
        List<ApprovalRequest> rows = jdbc.query(
                "SELECT " + COLUMNS + " FROM approval_requests WHERE id = :id",
                Map.of("id", id),
                ApprovalRepository::mapRow);
        return rows.stream().findFirst();
    }

    public record VisibleApprovalRow(ApprovalRequest request, String requesterDeptCode) {}

    public List<VisibleApprovalRow> findVisible(
            long viewerId,
            String viewerDeptCode,
            boolean executive,
            boolean deptApprover,
            ApprovalStatus statusFilter,
            int limit) {
        StringBuilder sql = new StringBuilder("""
                SELECT a.id, a.requester_id, a.action_type, a.payload::text AS payload, a.status,
                       a.reviewer_id, a.review_comment, a.created_at, a.reviewed_at,
                       u.dept_code AS requester_dept_code
                FROM approval_requests a
                JOIN users u ON u.id = a.requester_id
                WHERE 1 = 1
                """);
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("viewerId", viewerId)
                .addValue("limit", limit);
        if (!executive) {
            if (deptApprover) {
                sql.append(" AND (a.requester_id = :viewerId OR UPPER(u.dept_code) = UPPER(:viewerDeptCode))");
                params.addValue("viewerDeptCode", viewerDeptCode);
            } else {
                sql.append(" AND a.requester_id = :viewerId");
            }
        }
        if (statusFilter != null) {
            sql.append(" AND a.status = :statusFilter");
            params.addValue("statusFilter", statusFilter.name());
        }
        sql.append(" ORDER BY a.created_at DESC, a.id DESC LIMIT :limit");
        return jdbc.query(sql.toString(), params,
                (rs, rowNum) -> new VisibleApprovalRow(mapRow(rs, rowNum), rs.getString("requester_dept_code")));
    }

    public Optional<String> findRequesterDeptCode(long requesterId) {
        List<String> rows = jdbc.query(
                "SELECT dept_code FROM users WHERE id = :userId",
                Map.of("userId", requesterId),
                (rs, rowNum) -> rs.getString("dept_code"));
        return rows.stream().findFirst();
    }

    public Optional<ApprovalRequest> findByIdForUpdate(long id) {
        List<ApprovalRequest> rows = jdbc.query(
                "SELECT " + COLUMNS + " FROM approval_requests WHERE id = :id FOR UPDATE",
                Map.of("id", id),
                ApprovalRepository::mapRow);
        return rows.stream().findFirst();
    }

    public Optional<ApprovalRequest> transitionIfPending(
            long id,
            ApprovalStatus targetStatus,
            long reviewerId,
            String reviewComment) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", id)
                .addValue("targetStatus", targetStatus.name())
                .addValue("reviewerId", reviewerId)
                .addValue("reviewComment", reviewComment);
        List<ApprovalRequest> rows = jdbc.query("""
                UPDATE approval_requests
                SET status = :targetStatus,
                    reviewer_id = :reviewerId,
                    review_comment = :reviewComment,
                    reviewed_at = NOW()
                WHERE id = :id
                  AND status = 'PENDING'
                RETURNING\s""" + COLUMNS,
                params,
                ApprovalRepository::mapRow);
        return rows.stream().findFirst();
    }

    private static ApprovalRequest mapRow(ResultSet rs, int rowNum) throws SQLException {
        Long reviewerId = rs.getObject("reviewer_id", Long.class);
        return new ApprovalRequest(
                rs.getLong("id"),
                rs.getLong("requester_id"),
                rs.getString("action_type"),
                rs.getString("payload"),
                ApprovalStatus.valueOf(rs.getString("status")),
                reviewerId,
                rs.getString("review_comment"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("reviewed_at", OffsetDateTime.class));
    }
}
