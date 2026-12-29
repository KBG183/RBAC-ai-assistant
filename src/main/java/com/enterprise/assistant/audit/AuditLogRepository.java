package com.enterprise.assistant.audit;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AuditLogRepository {
    private static final int MAX_TEXT_PREVIEW_LENGTH = 500;

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedJdbc;

    public AuditLogRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedJdbc = jdbcTemplate != null ? new NamedParameterJdbcTemplate(jdbcTemplate) : null;
    }

    public void insert(
            Long userId,
            String username,
            String deptCode,
            int roleLevel,
            String queryText,
            List<Long> referencedChunkIds,
            String responseText,
            String modelProvider,
            String modelName,
            long latencyMs) {
        Long[] chunkArray = referencedChunkIds == null
                ? new Long[0]
                : referencedChunkIds.toArray(Long[]::new);

        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO audit_logs (
                        user_id, username, dept_code, role_level, query_text,
                        referenced_chunk_ids, response_text, model_provider, model_name, latency_ms
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """);
            if (userId != null) {
                ps.setLong(1, userId);
            } else {
                ps.setNull(1, java.sql.Types.BIGINT);
            }
            ps.setString(2, username);
            ps.setString(3, deptCode);
            ps.setInt(4, roleLevel);
            ps.setString(5, queryText);
            Array sqlArray = connection.createArrayOf("bigint", chunkArray);
            ps.setArray(6, sqlArray);
            ps.setString(7, responseText);
            ps.setString(8, modelProvider);
            ps.setString(9, modelName);
            ps.setLong(10, latencyMs);
            return ps;
        });
    }

    public List<AuditLogSummaryResponse> findForAdmin(String username, String deptCode, int limit) {
        if (namedJdbc == null) {
            throw new IllegalStateException("JdbcTemplate is required for audit log queries.");
        }
        StringBuilder sql = new StringBuilder("""
                SELECT id, user_id, username, dept_code, role_level, query_text,
                       referenced_chunk_ids, response_text, model_provider, model_name,
                       latency_ms, created_at
                FROM audit_logs
                WHERE 1 = 1
                """);
        MapSqlParameterSource params = new MapSqlParameterSource();
        if (username != null && !username.isBlank()) {
            sql.append(" AND username = :username");
            params.addValue("username", username.trim());
        }
        if (deptCode != null && !deptCode.isBlank()) {
            sql.append(" AND dept_code = :deptCode");
            params.addValue("deptCode", deptCode.trim());
        }
        sql.append(" ORDER BY id DESC LIMIT :limit");
        params.addValue("limit", limit);
        return namedJdbc.query(sql.toString(), params, AuditLogRepository::mapSummaryRow);
    }

    public List<AuditLogSummaryResponse> findByUserId(long userId, int limit) {
        if (namedJdbc == null) {
            throw new IllegalStateException("JdbcTemplate is required for audit log queries.");
        }
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("userId", userId)
                .addValue("limit", limit);
        return namedJdbc.query("""
                SELECT id, user_id, username, dept_code, role_level, query_text,
                       referenced_chunk_ids, response_text, model_provider, model_name,
                       latency_ms, created_at
                FROM audit_logs
                WHERE user_id = :userId
                ORDER BY id DESC
                LIMIT :limit
                """, params, AuditLogRepository::mapSummaryRow);
    }

    private static AuditLogSummaryResponse mapSummaryRow(ResultSet rs, int rowNum) throws SQLException {
        Long userId = rs.getObject("user_id", Long.class);
        Long latencyMs = rs.getObject("latency_ms", Long.class);
        Array chunkArr = rs.getArray("referenced_chunk_ids");
        List<Long> chunkIds = List.of();
        if (chunkArr != null) {
            try {
                Object raw = chunkArr.getArray();
                if (raw instanceof Long[] longs) {
                    chunkIds = Arrays.asList(longs);
                }
            } finally {
                chunkArr.free();
            }
        }
        return new AuditLogSummaryResponse(
                rs.getLong("id"),
                userId,
                rs.getString("username"),
                rs.getString("dept_code"),
                rs.getInt("role_level"),
                truncate(rs.getString("query_text")),
                chunkIds,
                truncate(rs.getString("response_text")),
                rs.getString("model_provider"),
                rs.getString("model_name"),
                latencyMs,
                rs.getObject("created_at", OffsetDateTime.class),
                false);
    }

    private static String truncate(String value) {
        if (value == null || value.length() <= MAX_TEXT_PREVIEW_LENGTH) {
            return value;
        }
        return value.substring(0, MAX_TEXT_PREVIEW_LENGTH) + "...";
    }
}
