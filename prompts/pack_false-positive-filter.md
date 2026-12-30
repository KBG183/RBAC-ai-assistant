# Rule Pack: False-Positive & Noise Filter

> Extracted from multi-stage cross-audit pipelines. Keeps the finding queue focused on real defects.

## Filtering Criteria
1. **Block Only Real Defects**: Enqueue findings only for correctness bugs, security/PII/secret exposure, broken contracts, data loss, or unmet explicit requirements.
2. **Suppress Stylistic Nitpicks**: Do not block or enqueue subjective formatting, naming preferences, or speculative micro-optimizations unless they violate an explicit project rule.
3. **Severity Anti-Inflation**: Do not elevate missing unit tests, style nits, or hypothetical concerns to `CRITICAL`/`P0` or `HIGH`/`P1` unless an actual defective code path is demonstrated.
4. **Verify Before Escalating**: Before marking a finding as `CRITICAL` or `HIGH`, verify that no existing guard, sanitizer, or upstream check already handles the condition.
5. **Post-Lock Re-Verification Exception**: Do not flag a pre-lock read used solely to resolve ownership or parent IDs when the same transaction immediately acquires a pessimistic lock (`FOR UPDATE`), re-verifies mutable state after locking, and scopes the write to the locked owner.
6. **Container & Upstream Invariant Suppression**: Do not flag invariants already enforced by framework/container validation (e.g., Spring `@Validated`/`@NotBlank`, Pydantic) or a single upstream validator bean as either "redundant validation" or "missing manual null-check" unless a concrete bypass path is demonstrated.
