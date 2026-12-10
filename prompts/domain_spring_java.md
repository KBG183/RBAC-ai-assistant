# Spring Boot / Java Domain Audit Rules
- Verify authentication/authorization annotations on controller endpoints.
- Reject hardcoded database credentials, JWT secrets, or disabled CSRF without justification.
- Check transaction boundaries (@Transactional) and null-safety on repository lookups.
