package com.enterprise.assistant.config;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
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

    private static final String SELECT_USER_ID_SQL = """
            SELECT id FROM users WHERE username = ?
            """;
    private static final String INSERT_PAYROLL_SQL = """
            INSERT INTO payroll_records (
                user_id, pay_month, base_salary, allowance_amount,
                deduction_amount, net_salary, currency, paid_at
            )
            VALUES (?, ?, ?, ?, ?, ?, 'KRW', ?)
            ON CONFLICT (user_id, pay_month) DO NOTHING
            """;
    private static final String INSERT_LEAVE_BALANCE_SQL = """
            INSERT INTO leave_balances (user_id, leave_year, total_days, used_days, remaining_days)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (user_id, leave_year) DO NOTHING
            """;

    private static final List<SeedUser> SEED_USERS = List.of(
            new SeedUser("dev_sales_staff", "SALES", 10, "STAFF", 3_800_000L, new BigDecimal("15.00"), new BigDecimal("3.00")),
            new SeedUser("dev_sales_manager", "SALES", 30, "MANAGER", 5_200_000L, new BigDecimal("18.00"), new BigDecimal("4.50")),
            new SeedUser("dev_hr_manager", "HR", 30, "MANAGER", 5_000_000L, new BigDecimal("18.00"), new BigDecimal("2.00")),
            new SeedUser("dev_admin", "IT", 50, "ADMIN", 6_000_000L, new BigDecimal("20.00"), new BigDecimal("5.00"))
    );
    private final JdbcTemplate jdbcTemplate;
    private final BCryptPasswordEncoder passwordEncoder;
    private final String seedCredential;

    public DevSeedInitializer(
            JdbcTemplate jdbcTemplate,
            BCryptPasswordEncoder passwordEncoder,
            @Value("${app.dev-seed.credential:}") String seedCredential) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate is required");
        this.passwordEncoder = Objects.requireNonNull(passwordEncoder, "passwordEncoder is required");
        this.seedCredential = seedCredential;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (seedCredential == null || seedCredential.isBlank()) {
            throw new IllegalStateException(
                    "app.dev-seed.credential must be configured when app.dev-seed.enabled=true.");
        }
        for (SeedUser user : SEED_USERS) {
            jdbcTemplate.update(
                    INSERT_USER_SQL,
                    user.username(),
                    passwordEncoder.encode(seedCredential),
                    user.deptCode(),
                    user.roleLevel(),
                    user.roleName());
            jdbcTemplate.query(
                            SELECT_USER_ID_SQL,
                            (rs, rowNum) -> rs.getLong("id"),
                            user.username())
                    .stream()
                    .findFirst()
                    .ifPresent(userId -> seedPersonalWorkData(userId, user));
        }
        log.info("Dev user seeding completed idempotently ({} definitions checked).", SEED_USERS.size());
    }

    private void seedPersonalWorkData(long userId, SeedUser user) {
        long allowance = 300_000L;
        long deduction = Math.round(user.baseSalary() * 0.12);
        long net = user.baseSalary() + allowance - deduction;
        jdbcTemplate.update(
                INSERT_PAYROLL_SQL,
                userId, "2026-11", user.baseSalary(), allowance, deduction, net, Date.valueOf(LocalDate.of(2026, 11, 25)));
        jdbcTemplate.update(
                INSERT_PAYROLL_SQL,
                userId, "2026-12", user.baseSalary(), allowance, deduction, net, Date.valueOf(LocalDate.of(2026, 12, 24)));

        BigDecimal remaining = user.totalLeaveDays().subtract(user.usedLeaveDays());
        jdbcTemplate.update(
                INSERT_LEAVE_BALANCE_SQL,
                userId, 2026, user.totalLeaveDays(), user.usedLeaveDays(), remaining);
    }

    private record SeedUser(
            String username,
            String deptCode,
            int roleLevel,
            String roleName,
            long baseSalary,
            BigDecimal totalLeaveDays,
            BigDecimal usedLeaveDays) {}
}
