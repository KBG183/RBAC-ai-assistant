# Rule Pack: Enterprise AI / RAG RBAC & HITL Governance

> Extracted from Enterprise RBAC AI Assistant architecture and Day 1-5 audit findings. Enforces fail-closed authorization, prompt-injection isolation, embedding dimension parity, and atomic HITL auditability.

## 1. RBAC Pre-Filtering Before Vector Ranking (P0)
1. **[P0] SQL-Level Pre-Filter**: Vector similarity queries (`pgvector` `<=>`, `<->`, `<#>`) MUST enforce department (`allowed_dept = 'ALL' OR allowed_dept = :deptCode`) and role level (`min_role_level <= :roleLevel`) in the `WHERE` clause before `ORDER BY ... LIMIT :topK`. Post-filtering in Java after retrieval is a P0 authorization bypass.
   - *Detection hint*: Inspect `*Repository.java` and `*.sql` for vector distance ordering without both `deptCode` and `roleLevel` predicates in the same query.
2. **[P0] Principal Fail-Closed Guard**: Reject (`IllegalArgumentException` / `401` / `403`) any request where `principal`, `userId`, `deptCode`, or `roleLevel` is null/blank before embedding or retrieval runs. Never default missing departments to `'ALL'` or missing roles to a privileged level.
   - *Detection hint*: Check `*Service.java` and `*Security*.java` entry points for missing null/blank checks on principal attributes.

## 2. Prompt Injection & Untrusted Excerpt Isolation (P1)
1. **[P1] Query Validation & Excerpt Framing**: Validate user queries before embedding/LLM calls (`PromptInjectionGuard`), wrap retrieved chunks in explicit untrusted delimiters (e.g., `<excerpts>`), and instruct the system prompt to treat excerpts strictly as data.
   - *Detection hint*: Check RAG prompt assembly in `*Service.java` for raw string concatenation of user queries or chunk content without sanitization/delimiters.
2. **[P1] Zero-Source Safe Refusal**: When zero authorized chunks are retrieved, return a fixed deterministic refusal without calling the chat LLM.
   - *Detection hint*: Verify early return before `ChatClient` invocation when retrieved chunk list is empty.

## 3. Embedding Dimension & Profile Parity (P1)
1. **[P1] Provider Dimension Consistency**: Embedding client requests for OpenAI-compatible providers MUST send explicit `dimensions` matching the `pgvector` schema (`vector(N)`) when configured (e.g., `openai` `text-embedding-3-small` with `1024`), and profile configs (`application-*.yml`) must match DDL dimensions.
   - *Detection hint*: Compare `V*.sql` `vector(N)` with `application*.yml` `embedding-dimensions` and `*EmbeddingClient.java` request DTOs.

## 4. HITL Approval State Machine & Fail-Closed Audit Trail (P1/P2)
1. **[P1] Creator/Approver Separation & Atomic Transition**: Approval endpoints MUST enforce `creator != approver`, server-side role/department authorization, and atomic compare-and-set (`WHERE id = :id AND status = 'PENDING'`) so concurrent approvals cannot double-execute.
   - *Detection hint*: Inspect `*Approval*Service.java` and `*Repository.java` for non-atomic read-then-save transitions or missing actor equality checks.
2. **[P1] Mandatory & Fail-Closed Audit Logging**: Every query and approval decision—including denied, blocked, and exception paths—MUST persist an audit record without raw PII/secrets. Failure to write an audit log must abort/propagate rather than silently succeeding.
   - *Detection hint*: Check `catch` / `finally` blocks in `*Service.java` for swallowed audit exceptions or missing failure-path audit writes.

## 5. Proof-First & No Noise (P2)
- **[P2] Citation Requirement**: Every finding MUST cite exact `[file:line]` and concrete bypass/mismatch evidence; do not report speculative defects on uninspected files.
