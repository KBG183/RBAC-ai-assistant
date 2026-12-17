-- Personal work tables for v1.1 (Part 11): payroll records and leave balances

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
