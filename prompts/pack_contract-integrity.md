# Rule Pack: Cross-Layer Contract Integrity

> Extracted from live E2E production incident analysis. Catches schema, ORM/mapper, exception-status, and UI-to-API contract drift that unit tests with mocks miss.

## 1. Schema <-> Persistence / Mapper Contract
1. **Column & Table Name Parity**: Every SQL table, column, and alias referenced in ORM/mapper files (`*Mapper.xml`, SQL queries, JPQL/native queries) must match the authoritative DDL (`schema.sql` or migration scripts) verbatim.
2. **Select Return-Type Parity (MyBatis)**: Mapper interface methods bound to `<select>` (including `SELECT ... FOR UPDATE` pessimistic locks) MUST NOT return `void`. They must declare a scalar, wrapper (`Long`), or entity return type matching `resultType`/`resultMap`.
3. **NOT NULL Initialization**: Columns declared `NOT NULL` without a database `DEFAULT` must be populated with non-null defaults in DTO/Service logic across all creation paths (including new/empty-baseline requests).

## 2. Controller / Exception <-> HTTP Status Contract
1. **Status-Code Preservation**: Global exception handlers (`@RestControllerAdvice`, `@ExceptionHandler(Exception.class)`) MUST NOT swallow `ResponseStatusException` (or framework auth/validation exceptions) into generic `500 Internal Server Error` responses. Preserve `400`, `403`, `404`, and `409` status codes accurately.

## 3. UI / Template <-> Backend API & Static Asset Contract
1. **Payload Key & Seed Parity**: Frontend `fetch`/form JSON keys, query parameter names, enum values, and `<select>` option IDs/labels must match the backend DTO fields and seed data (`data.sql` / migrations) verbatim.
2. **Asset & Navigation Validity**: Referenced external CDN script/CSS paths and internal navigation `<a href>` routes must correspond to valid, existing endpoints/assets (no silent 404s or broken locale bundles).

## 4. Proof-First & No Noise
- Every finding MUST cite exact `[fileA:line]` vs `[fileB:line]` contract mismatch evidence from the inspected files.
- Do NOT speculate about uninspected files or report style preferences.
