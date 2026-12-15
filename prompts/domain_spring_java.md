# Spring Boot / Java Domain Audit Rules
- Verify authentication/authorization annotations on controller endpoints.
- Reject hardcoded database credentials, JWT secrets, or disabled CSRF without justification.
- Check transaction boundaries (@Transactional) and null-safety on repository lookups.
- Do not emit contradictory redundant-validation vs missing-null-check findings on properties already constrained by Spring `@Validated` / `@NotBlank` or validated upstream in the same configuration bean.
