# Spring Boot / Java Domain Audit Rules
- Verify authentication/authorization annotations on controller endpoints.
- Reject hardcoded database credentials, JWT secrets, or disabled CSRF without justification.
- Check transaction boundaries (@Transactional) and null-safety on repository lookups.
- Do not emit contradictory redundant-validation vs missing-null-check findings on properties already constrained by Spring `@Validated` / `@NotBlank` or validated upstream in the same configuration bean.
- Do not request null checks on Java primitive values (`int`, `long`, `boolean`, `double`, `float`, `char`, `byte`, `short`). Continue checking HTTP binding failures, missing inputs, range constraints, and nullable wrapper unboxing.
- Do not report missing controller-level audit or exception handling solely because it is delegated to an injected service, scoped `@RestControllerAdvice`, `@ExceptionHandler`, or `AuthenticationEntryPoint`. Verify the actual execution path, handler applicability, exception coverage, fail-closed audit persistence, and absence of swallowed exceptions; if supporting code is unavailable, mark coverage as `UNVERIFIED` rather than `PASS`.
- Independently verify authorization (`@PreAuthorize`, `@Secured`, method-level security), ownership enforcement (IDOR), and transaction/audit rollback behavior regardless of delegated handling.
