# Part 11 Design Specification (Phase 7-1: Personal Work Tables & Domain Foundation)

## 1. Scope
- **Part 11 (This Design)**: Flyway `V2__personal_work_tables.sql` (`payroll_records`, `leave_balances`), idempotent `@Profile("dev")` seed data in `DevSeedInitializer`, Java domain records (`PayrollRecord`, `LeaveBalance`), `PersonalWorkRepository`, and unit/schema validation tests.
- **Part 12 (Next Part)**: `PersonalWorkService` / `PersonalWorkController` with strict `user_id == principal.userId()` IDOR defense, audit logging on denial, and integration tests.

## 2. Database Schema (`V2__personal_work_tables.sql`)
```sql
CREATE TABLE payroll_records (
    id               BIGSERIAL PRIMARY KEY,
    user_id          BIGINT      NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    pay_month        VARCHAR(7)  NOT NULL,
    base_salary      BIGINT      NOT NULL CHECK (base_salary >= 0),
    allowance_amount BIGINT      NOT NULL DEFAULT 0 CHECK (allowance_amount >= 0),
    deduction_amount BIGINT      NOT NULL DEFAULT 0 CHECK (deduction_amount >= 0),
    net_salary       BIGINT      NOT NULL CHECK (
        net_salary >= 0 AND net_salary = base_salary + allowance_amount - deduction_amount
    ),
    currency         VARCHAR(10) NOT NULL DEFAULT 'KRW',
    paid_at          DATE        NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_payroll_records_pay_month
        CHECK (pay_month ~ '^\d{4}-(0[1-9]|1[0-2])$'),
    CONSTRAINT uq_payroll_records_user_month
        UNIQUE (user_id, pay_month)
);

CREATE INDEX idx_payroll_records_user_month
    ON payroll_records (user_id, pay_month DESC);

CREATE TABLE leave_balances (
    id             BIGSERIAL PRIMARY KEY,
    user_id        BIGINT        NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    leave_year     INT           NOT NULL CHECK (leave_year BETWEEN 2000 AND 2100),
    total_days     NUMERIC(5, 2) NOT NULL CHECK (total_days <> 'NaN'::numeric AND total_days >= 0),
    used_days      NUMERIC(5, 2) NOT NULL DEFAULT 0 CHECK (used_days <> 'NaN'::numeric AND used_days >= 0),
    remaining_days NUMERIC(5, 2) NOT NULL CHECK (
        remaining_days <> 'NaN'::numeric AND remaining_days >= 0 AND remaining_days = total_days - used_days
    ),
    updated_at     TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_leave_balances_user_year
        UNIQUE (user_id, leave_year)
);

CREATE INDEX idx_leave_balances_user_year
    ON leave_balances (user_id, leave_year DESC);
```

## 3. Domain & Repository (`com.enterprise.assistant.personal`)
- `PayrollRecord(Long id, long userId, String payMonth, long baseSalary, long allowanceAmount, long deductionAmount, long netSalary, String currency, LocalDate paidAt, OffsetDateTime createdAt)`
- `LeaveBalance(Long id, long userId, int leaveYear, BigDecimal totalDays, BigDecimal usedDays, BigDecimal remainingDays, OffsetDateTime updatedAt)`
- `PersonalWorkRepository` (`NamedParameterJdbcTemplate`):
  - Every query binds `WHERE user_id = :userId` (`principalUserId`) directly to prevent cross-user leakage.
  - `findPayrollByUserAndMonth(long principalUserId, String payMonth)`
  - `findRecentPayrollsByUser(long principalUserId, int limit)` (clamped `1..24`)
  - `findLeaveBalanceByUserAndYear(long principalUserId, int leaveYear)`
  - `deductLeaveDays(long principalUserId, int leaveYear, BigDecimal days)` (atomic conditional update for Part 13~14 HITL execution):
    - Validates `days != null && days.compareTo(BigDecimal.ZERO) > 0` and exact scale 2 representability via `days.setScale(2, RoundingMode.UNNECESSARY)` (rejecting sub-0.01 precision such as `0.001`).
    - `UPDATE leave_balances SET used_days = used_days + :days, remaining_days = remaining_days - :days, updated_at = NOW() WHERE user_id = :userId AND leave_year = :leaveYear AND remaining_days >= :days RETURNING ...`

## 4. Idempotent Dev Seeder (`DevSeedInitializer`)
- Look up `users.id` by `username` for `SEED_USERS`.
- Seed 2 months of `payroll_records` and current-year `leave_balances` per seeded user with `ON CONFLICT DO NOTHING`.
