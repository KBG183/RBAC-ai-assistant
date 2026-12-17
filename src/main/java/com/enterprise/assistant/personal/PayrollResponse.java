package com.enterprise.assistant.personal;

import java.time.LocalDate;

/**
 * Allowlisted API response DTO for a user's monthly payroll statement.
 * Excludes internal surrogate keys and user identifiers.
 */
public record PayrollResponse(
        String payMonth,
        long baseSalary,
        long allowanceAmount,
        long deductionAmount,
        long netSalary,
        String currency,
        LocalDate paidAt) {

    public static PayrollResponse from(PayrollRecord record) {
        return new PayrollResponse(
                record.payMonth(),
                record.baseSalary(),
                record.allowanceAmount(),
                record.deductionAmount(),
                record.netSalary(),
                record.currency(),
                record.paidAt());
    }
}
