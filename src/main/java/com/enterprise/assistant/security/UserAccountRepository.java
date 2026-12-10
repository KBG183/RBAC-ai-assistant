package com.enterprise.assistant.security;

import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class UserAccountRepository {
    private final JdbcClient jdbc;

    public UserAccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<AssistantUserPrincipal> findByUsername(String username) {
        if (username == null || username.isBlank()) {
            return Optional.empty();
        }
        return jdbc.sql("""
                        SELECT id, username, password_hash, dept_code, role_level, role_name
                        FROM users
                        WHERE username = :username
                        """)
                .param("username", username)
                .query((rs, rowNum) -> new AssistantUserPrincipal(
                        rs.getLong("id"),
                        rs.getString("username"),
                        rs.getString("password_hash"),
                        rs.getString("dept_code"),
                        rs.getInt("role_level"),
                        rs.getString("role_name")))
                .optional();
    }
}
