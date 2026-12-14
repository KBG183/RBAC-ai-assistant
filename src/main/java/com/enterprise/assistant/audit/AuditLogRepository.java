package com.enterprise.assistant.audit;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AuditLogRepository {
    private final JdbcTemplate jdbcTemplate;

    public AuditLogRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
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
}
