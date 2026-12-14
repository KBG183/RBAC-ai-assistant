package com.enterprise.assistant.rag;

import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class RagChunkRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public RagChunkRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long saveDocument(String title, String sourcePath, String allowedDept, int minRoleLevel) {
        return jdbc.queryForObject("""
                INSERT INTO documents (title, source_path, allowed_dept, min_role_level)
                VALUES (:title, :sourcePath, :allowedDept, :minRoleLevel)
                RETURNING id
                """, Map.of("title", title, "sourcePath", sourcePath,
                "allowedDept", allowedDept, "minRoleLevel", minRoleLevel), Long.class);
    }

    public void saveChunk(long documentId, int chunkIndex, int pageNumber, String content,
                          String allowedDept, int minRoleLevel, float[] embedding) {
        jdbc.update("""
                INSERT INTO document_chunks (document_id, chunk_index, page_number, content,
                                             allowed_dept, min_role_level, embedding)
                VALUES (:documentId, :chunkIndex, :pageNumber, :content,
                        :allowedDept, :minRoleLevel, CAST(:embedding AS vector))
                """, Map.of("documentId", documentId, "chunkIndex", chunkIndex,
                "pageNumber", pageNumber, "content", content, "allowedDept", allowedDept,
                "minRoleLevel", minRoleLevel, "embedding", vectorLiteral(embedding)));
    }

    public List<DocumentChunkSearchResult> searchAuthorizedChunks(float[] queryVector, String userDept,
                                                                   int userRoleLevel, int topK) {
        return jdbc.query("""
                SELECT dc.id AS chunk_id, d.id AS document_id, d.title, d.source_path,
                       dc.page_number, dc.content,
                       dc.embedding <=> CAST(:queryVector AS vector) AS distance
                FROM document_chunks dc
                JOIN documents d ON d.id = dc.document_id
                WHERE (d.allowed_dept = 'ALL' OR d.allowed_dept = :userDept)
                  AND d.min_role_level <= :userRoleLevel
                  AND (dc.allowed_dept = 'ALL' OR dc.allowed_dept = :userDept)
                  AND dc.min_role_level <= :userRoleLevel
                ORDER BY dc.embedding <=> CAST(:queryVector AS vector) ASC
                LIMIT :topK
                """, Map.of("queryVector", vectorLiteral(queryVector), "userDept", userDept,
                "userRoleLevel", userRoleLevel, "topK", topK),
                (rs, row) -> new DocumentChunkSearchResult(rs.getLong("chunk_id"), rs.getLong("document_id"),
                        rs.getString("title"), rs.getString("source_path"), rs.getInt("page_number"),
                        rs.getString("content"), rs.getDouble("distance")));
    }

    private static String vectorLiteral(float[] vector) {
        if (vector == null || vector.length == 0) {
            throw new IllegalArgumentException("Embedding vector must not be null or empty.");
        }
        StringJoiner result = new StringJoiner(",", "[", "]");
        for (float coordinate : vector) {
            if (!Float.isFinite(coordinate)) {
                throw new IllegalArgumentException("Embedding coordinates must be finite.");
            }
            result.add(Float.toString(coordinate));
        }
        return result.toString();
    }
}
