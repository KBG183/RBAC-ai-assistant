package com.enterprise.assistant.personal;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Persistence repository for personal payroll and leave balance records.
 * Every query binds {@code user_id = :userId} directly to prevent cross-user data leakage.
 */
@Repository
public class PersonalWorkRepository {
    private static final Pattern PAY_MONTH_PATTERN = Pattern.compile("^\\d{4}-(0[1-9]|1[0-2])$");
    private static final int MAX_PAYROLL_LIMIT = 24;
    private static final int MIN_YEAR = 2000;
    private static final int MAX_YEAR = 2100;

    private static final String PAYROLL_COLUMNS = """
            id, user_id, pay_month, base_salary, allowance_amount,
            deduction_amount, net_salary, currency, paid_at, created_at
            """;

    private static final String LEAVE_COLUMNS = """
            id, user_id, leave_year, total_days, used_days, remaining_days, updated_at
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public PersonalWorkRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc is required");
    }

    public Optional<PayrollRecord> findPayrollByUserAndMonth(long principalUserId, String payMonth) {
        validateUserId(principalUserId);
        if (payMonth == null || !PAY_MONTH_PATTERN.matcher(payMonth).matches()) {
            throw new IllegalArgumentException("payMonth must match YYYY-MM format");
        }
        List<PayrollRecord> rows = jdbc.query(
                "SELECT " + PAYROLL_COLUMNS
                        + " FROM payroll_records WHERE user_id = :userId AND pay_month = :payMonth",
                Map.of("userId", principalUserId, "payMonth", payMonth),
                PersonalWorkRepository::mapPayrollRow);
        return rows.stream().findFirst();
    }

    public List<PayrollRecord> findRecentPayrollsByUser(long principalUserId, int limit) {
        validateUserId(principalUserId);
        int boundedLimit = Math.max(1, Math.min(limit, MAX_PAYROLL_LIMIT));
        return jdbc.query(
                "SELECT " + PAYROLL_COLUMNS
                        + " FROM payroll_records WHERE user_id = :userId ORDER BY pay_month DESC LIMIT :limit",
                Map.of("userId", principalUserId, "limit", boundedLimit),
                PersonalWorkRepository::mapPayrollRow);
    }

    public Optional<LeaveBalance> findLeaveBalanceByUserAndYear(long principalUserId, int leaveYear) {
        validateUserId(principalUserId);
        validateLeaveYear(leaveYear);
        List<LeaveBalance> rows = jdbc.query(
                "SELECT " + LEAVE_COLUMNS
                        + " FROM leave_balances WHERE user_id = :userId AND leave_year = :leaveYear",
                Map.of("userId", principalUserId, "leaveYear", leaveYear),
                PersonalWorkRepository::mapLeaveRow);
        return rows.stream().findFirst();
    }

    /**
     * Atomically deducts annual leave days when sufficient balance remains.
     * Enforces exact scale-2 representability to prevent sub-0.01 rounding bypasses.
     */
    public Optional<LeaveBalance> deductLeaveDays(long principalUserId, int leaveYear, BigDecimal days) {
        validateUserId(principalUserId);
        validateLeaveYear(leaveYear);
        BigDecimal normalizedDays = validatePositiveScaleTwo(days);

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("userId", principalUserId)
                .addValue("leaveYear", leaveYear)
                .addValue("days", normalizedDays);

        List<LeaveBalance> rows = jdbc.query("""
                UPDATE leave_balances
                SET used_days = used_days + :days,
                    remaining_days = remaining_days - :days,
                    updated_at = NOW()
                WHERE user_id = :userId
                  AND leave_year = :leaveYear
                  AND remaining_days >= :days
                RETURNING\s""" + LEAVE_COLUMNS,
                params,
                PersonalWorkRepository::mapLeaveRow);
        return rows.stream().findFirst();
    }

    private static void validateUserId(long userId) {
        if (userId <= 0) {
            throw new IllegalArgumentException("principalUserId must be positive");
        }
    }

    private static void validateLeaveYear(int leaveYear) {
        if (leaveYear < MIN_YEAR || leaveYear > MAX_YEAR) {
            throw new IllegalArgumentException("leaveYear must be between 2000 and 2100");
        }
    }

    static BigDecimal validatePositiveScaleTwo(BigDecimal days) {
        if (days == null || days.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("days must be positive");
        }
        try {
            return days.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("days must have at most 2 decimal places", ex);
        }
    }

    private static PayrollRecord mapPayrollRow(ResultSet rs, int rowNum) throws SQLException {
        return new PayrollRecord(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("pay_month"),
                rs.getLong("base_salary"),
                rs.getLong("allowance_amount"),
                rs.getLong("deduction_amount"),
                rs.getLong("net_salary"),
                rs.getString("currency"),
                rs.getObject("paid_at", LocalDate.class),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    private static LeaveBalance mapLeaveRow(ResultSet rs, int rowNum) throws SQLException {
        return new LeaveBalance(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getInt("leave_year"),
                rs.getBigDecimal("total_days"),
                rs.getBigDecimal("used_days"),
                rs.getBigDecimal("remaining_days"),
                rs.getObject("updated_at", OffsetDateTime.class));
    }
}
