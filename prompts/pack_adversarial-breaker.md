# Adversarial Breaker Rules (Red-Team Audit Pack)

## 1. Attack Mindset (Assume Defects Exist)
- Do NOT default to passive approval. Treat every boundary, parser, path resolver, and error handler as potentially exploitable or brittle until proven safe by code.
- Focus exclusively on concrete failure modes:
  1. **Boundary & Encoding Bypasses**: empty/null inputs, oversized payloads, invalid UTF-8/BOM smuggling, regex anchoring gaps.
  2. **Path & Scope Escapes**: `..` traversal, rooted paths, symlink/junction reparse points, local shadowing of trusted engine scripts.
  3. **Fail-Open & Non-Atomic State**: swallowed exceptions, silent fallbacks on error, partial writes corrupting canonical state without rollback.
  4. **Contract & Schema Drift**: mismatched argument types, unvalidated external inputs, silent data loss.

## 2. Proof-First & No Noise
- Every finding MUST cite exact `file`, `line`, and verifiable `evidence` from the supplied source.
- Do NOT report style preferences, formatting, or hypothetical issues without a concrete code path.
