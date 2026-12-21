# Part 13-14 Design Specification (Phase 7-2: Tool Calling & HITL Post-Approval Action Executor)

*Updated after L2 parallel pre-audit (`Qwen` + `Nvidia z-ai/glm-5.3-flash` + `Codex gpt-6.3-astra`).*

## 1. Scope
- **Part 13 (Tool Calling & Intent Routing)**:
  - Package `com.enterprise.assistant.tool` (aligned with `qa-profile.json` `TOOL_CALLING` domain).
  - Safe intent routing across 3 paths: **RAG query** (`RagQueryService`), **personal read tools** (`PersonalWorkService`), and **HITL draft creation** (`ApprovalService.createDraft`).
  - REST endpoint `POST /api/assistant/query` (`AssistantController`), plus `/api/assistant/` mapping in `SecurityConfig.resolveAuditOperation`.
- **Part 14 (HITL Post-Approval Action Executor & Idempotency)**:
  - Flyway migration `V3__approval_execution_log.sql` adding `approval_executions` with `UNIQUE (approval_request_id)` and `status IN ('SUCCEEDED')` (since failed executions roll back the transaction; durable failure auditing is written to `audit_logs` via a separate `REQUIRES_NEW` transaction).
  - Shared `LeaveRequestPayloadValidator` used by both `ToolIntentRouter` / `AssistantOrchestratorService` and `ApprovalService.createDraft` / `BusinessApprovalActionExecutor`.
  - `BusinessApprovalActionExecutor` (sole active `ApprovalActionExecutor` Spring bean; `@Component` removed from `LoggingApprovalActionExecutor` to eliminate silent-loss / qualifier collision) executing inside the single approval transaction (`Propagation.MANDATORY`).
  - Durable failure auditing via `ApprovalFailureAuditService` (`Propagation.REQUIRES_NEW`) executed after the business transaction rolls back.

## 2. Database Schema (`V3__approval_execution_log.sql`)
```sql
CREATE TABLE approval_executions (
    id                  BIGSERIAL PRIMARY KEY,
    approval_request_id BIGINT       NOT NULL REFERENCES approval_requests(id) ON DELETE RESTRICT,
    action_type         VARCHAR(100) NOT NULL,
    executor_name       VARCHAR(100) NOT NULL,
    status              VARCHAR(30)  NOT NULL,
    detail              TEXT,
    executed_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_approval_executions_request_id
        UNIQUE (approval_request_id),
    CONSTRAINT chk_approval_executions_status
        CHECK (status = 'SUCCEEDED')
);

CREATE INDEX idx_approval_executions_executed_at
    ON approval_executions (executed_at DESC);
```

- **Double-Execution & Shared-Balance Concurrency Defense**:
  1. Single physical transaction in `ApprovalService.transition(...)`: `SELECT ... FOR UPDATE` on `approval_requests` -> `status == PENDING` check -> `transitionIfPending` -> `BusinessApprovalActionExecutor.execute(...)` (`Propagation.MANDATORY`) -> `approval_executions` INSERT -> `PersonalWorkRepository.deductLeaveDays(...)` -> commit.
  2. `approval_executions` enforces `UNIQUE (approval_request_id)` so a second execution of the same request fails closed even under unexpected callers.
  3. Two distinct `LEAVE_REQUEST` approvals competing for the same employee's leave balance are serialized by PostgreSQL's atomic conditional `UPDATE leave_balances SET used_days = used_days + :days, remaining_days = remaining_days - :days, updated_at = NOW() WHERE user_id = :userId AND leave_year = :leaveYear AND remaining_days >= :days RETURNING ...`.
  4. On any failure (insufficient balance, duplicate execution, invalid payload, unsupported `actionType`), all 3 mutations roll back (`approval_requests` stays `PENDING`), and `ApprovalFailureAuditService` commits `[ERROR] <ExceptionClass>` to `audit_logs` in a separate `REQUIRES_NEW` transaction.

## 3. Part 13: Tool Calling & Intent Routing (`com.enterprise.assistant.tool`)
### 3.1 Allowed Intents & Deny-by-Default Argument Allow-Lists
| Intent (`intent`) | Downstream Service | Allowed Arg Keys (exact, case-sensitive) | Validation Rules |
|---|---|---|---|
| `RAG_QUERY` | `RagQueryService.query` | `topK` (optional) | Uses sanitized original user query (re-checked via `PromptInjectionGuard`); `topK` clamped to `1..20` (default `5`). RBAC pre-filter derived strictly from `principal`. |
| `PERSONAL_PAYROLL_GET` | `PersonalWorkService.getPayrollByMonth` | `payMonth` | Matches `^(20\d{2}|2100)-(0[1-9]|1[0-2])$`. Always binds `principal.userId()`. |
| `PERSONAL_PAYROLL_LIST` | `PersonalWorkService.getRecentPayrolls` | `limit` (optional) | Integer `1..24`, default `6` (matching `PersonalWorkService.DEFAULT_PAYROLL_LIMIT` / `MAX_PAYROLL_LIMIT`). Always binds `principal.userId()`. |
| `PERSONAL_LEAVE_BALANCE_GET` | `PersonalWorkService.getLeaveBalanceByYear` | `leaveYear` | Integer `2000..2100`. Always binds `principal.userId()`. |
| `HITL_LEAVE_REQUEST` | `ApprovalService.createDraft` | `leaveYear`, `days`, `reason` (optional) | `leaveYear` `2000..2100`; `days` positive, exact scale `<= 2`, `<= 365.00`; `reason` max 500 chars with control chars stripped. Creates `PENDING` draft only. |

### 3.2 Security & Validation Invariants
1. **Prompt Injection Guard**: `PromptInjectionGuard.validateAndSanitizeQuery(request.query())` runs before any LLM call and before passing the query to `RagQueryService`. Rejected queries return `400` (`PROMPT_INJECTION_REJECTED`) and are audited.
2. **Deny-by-Default Strict JSON Parsing** (Jackson 3 `JsonMapper`):
   - Rejects duplicate JSON keys (`StreamReadFeature.STRICT_DUPLICATE_DETECTION`).
   - Rejects trailing tokens (`DeserializationFeature.FAIL_ON_TRAILING_TOKENS`).
   - Rejects unknown / extra keys (including any case-variant identity key such as `userId`, `UserID`, `deptCode`, `roleLevel`, `onBehalfOf`, `requesterId`).
   - Bounded response size (max 4096 chars).
3. **Server-Side Identity Only**: `executor_name` in `approval_executions` is always the server-side constant `"business-approval-action-executor"`; approval actor and requester ownership always come from persisted DB / authenticated `AssistantUserPrincipal`.
4. **Minimized Draft View DTO**: `AssistantQueryResponse.approvalDraft` uses `ApprovalDraftView(long id, String actionType, ApprovalStatus status, OffsetDateTime createdAt)` to avoid exposing internal identifiers.
5. **AI Timeout / Provider Exception**: Any runtime exception from `ChatClient` skips all tool execution, records `[ERROR] <ExceptionClass>` in `audit_logs`, and returns `502` / `504` (timeout detection on `SocketTimeoutException` / `ResourceAccessException` timeout causes).
6. **Router Prompt Safety**: Explicitly instructs the model to classify informational/hypothetical leave questions as `RAG_QUERY` or `PERSONAL_LEAVE_BALANCE_GET`, never `HITL_LEAVE_REQUEST` unless the user explicitly asks to submit/apply for leave.

## 4. Part 14: HITL Post-Approval Action Executor
### 4.1 Core Classes
- `LeaveRequestPayload` (record): `(int leaveYear, BigDecimal days, String reason)`
- `LeaveRequestPayloadValidator`: strict Jackson 3 parser shared by `ToolIntentRouter`, `ApprovalService.createDraft` (when `actionType == "LEAVE_REQUEST"`), and `BusinessApprovalActionExecutor`. Enforces lexical scale `<= 2`, `> 0`, `<= 365.00`, `leaveYear` `2000..2100`, `reason` max 500 chars with control characters stripped, and deny-by-default key allow-list.
- `ApprovalExecutionRepository`: inserts `approval_executions` (`status = 'SUCCEEDED'`, `detail` sanitized & truncated to 1000 chars) and queries by `approval_request_id`.
- `ApprovalFailureAuditService`: `@Service` with `@Transactional(propagation = Propagation.REQUIRES_NEW)` committing failure audit records independently after rollback.
- `BusinessApprovalActionExecutor`: `@Service`, `@Transactional(propagation = Propagation.MANDATORY)`. Sole active Spring bean implementing `ApprovalActionExecutor`. Dispatches `LEAVE_REQUEST`; throws `UnsupportedOperationException` on unknown `actionType`.
- `LoggingApprovalActionExecutor`: `@Component` removed so no ambiguous bean or silent-loss path exists in the application context.

### 4.2 Compatibility
- `ApprovalService` preserves its existing 5-argument constructor for unit test compatibility and adds a Spring-injected 6-argument constructor receiving `ApprovalFailureAuditService`.
- Existing mocked unit tests (`ApprovalServiceTest`, `ApprovalControllerSecurityTest`) remain unaffected.
- `ApprovalService.createDraft` applies `LeaveRequestPayloadValidator` strictly when `actionType` equals `LEAVE_REQUEST` so drafts submitted directly via `POST /api/approvals` cannot bypass validation.

## 5. Verification Plan
- **Unit Tests**:
  - `LeaveRequestPayloadValidatorTest`: valid payload, unknown/identity keys, case-variant keys, duplicate JSON keys, trailing tokens, scale > 2 (including `1.000` lexical check), `days > 365`, control chars in `reason`.
  - `ToolIntentRouterTest`: all 5 valid intents, unknown intent, malformed JSON, duplicate keys, extra identity keys, `topK` clamp (`1..20`), `payMonth` year bounds (`2000..2100`), `ChatClient` timeout/exception propagation, informational leave query routed away from `HITL_LEAVE_REQUEST`.
  - `AssistantOrchestratorServiceTest`: prompt injection blocked before LLM, `principal.userId()` enforced on personal tools, `HITL_LEAVE_REQUEST` creates `PENDING` draft and returns minimized `ApprovalDraftView`, failure path records `[ERROR]` audit log.
  - `BusinessApprovalActionExecutorTest`: `LEAVE_REQUEST` records execution & deducts leave, insufficient balance throws and rolls back, duplicate execution throws, unsupported `actionType` throws.
- **WebMvc Tests**:
  - `AssistantControllerSecurityTest`: anonymous `401` + audit log, authenticated routing, `400` on prompt injection, `504` on timeout, `502` on provider failure.
- **Pipeline Gates**:
  - Inner loop: L0 (`./gradlew innerCheck`) + L1 (`Qwen + Nvidia z-ai/glm-5.3-flash`).
  - Part close: L2 (`Codex` 1-Shot) + L3/L4 (`OPEN = 0`).
