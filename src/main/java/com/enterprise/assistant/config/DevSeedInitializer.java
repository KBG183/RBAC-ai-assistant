package com.enterprise.assistant.config;

import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Idempotent development-only user seeder isolated to the 'dev' profile.
 * Requires explicit opt-in (app.dev-seed.enabled=true) and DEV_SEED_PASSWORD; skips fail-closed when unset.
 */
@Component
@Profile("dev")
@ConditionalOnProperty(name = "app.dev-seed.enabled", havingValue = "true", matchIfMissing = false)
public class DevSeedInitializer implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(DevSeedInitializer.class);
    private static final String INSERT_USER_SQL = """
            INSERT INTO users (username, password_hash, dept_code, role_level, role_name)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (username) DO NOTHING
            """;

    private static final List<SeedUser> SEED_USERS = List.of(
            new SeedUser("dev_sales_staff", "SALES", 10, "STAFF"),
            new SeedUser("dev_sales_manager", "SALES", 30, "MANAGER"),
            new SeedUser("dev_hr_manager", "HR", 30, "MANAGER"),
            new SeedUser("dev_admin", "IT", 50, "ADMIN")
    );

    private final JdbcTemplate jdbcTemplate;
    private final BCryptPasswordEncoder passwordEncoder;
    private final String seedPassword;

    public DevSeedInitializer(
            JdbcTemplate jdbcTemplate,
            BCryptPasswordEncoder passwordEncoder,
            @Value("${app.dev-seed.password:}") String seedPassword) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate is required");
        this.passwordEncoder = Objects.requireNonNull(passwordEncoder, "passwordEncoder is required");
        this.seedPassword = seedPassword;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (seedPassword == null || seedPassword.isBlank()) {
            log.info("Skipping dev user seeding because app.dev-seed.password is not configured.");
            return;
        }
        for (SeedUser user : SEED_USERS) {
            jdbcTemplate.update(
                    INSERT_USER_SQL,
                    user.username(),
                    passwordEncoder.encode(seedPassword),
                    user.deptCode(),
                    user.roleLevel(),
                    user.roleName());
        }
        log.info("Dev user seeding completed idempotently ({} definitions checked).", SEED_USERS.size());
    }

    private record SeedUser(String username, String deptCode, int roleLevel, String roleName) {}
}
