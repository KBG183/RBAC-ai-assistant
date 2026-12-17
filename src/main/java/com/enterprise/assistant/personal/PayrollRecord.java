package com.enterprise.assistant.personal;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * Immutable domain record representing a user's monthly payroll statement.
 */
public record PayrollRecord(
        Long id,
        long userId,
        String payMonth,
        long baseSalary,
        long allowanceAmount,
        long deductionAmount,
        long netSalary,
        String currency,
        LocalDate paidAt,
        OffsetDateTime createdAt) {
}
