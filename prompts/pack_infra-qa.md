# Rule Pack: QA Infrastructure & Pipeline Security (INFRA_QA)

> Extracted from production verification pipelines. Audits scripts, hooks, manifests, and build gates against fail-closed invariants.

## 1. Trust Boundary & Path Confinement
1. **Path Confinement**: All external or manifest-supplied relative paths must be confined to the repository root, blocking rooted paths, UNC paths, `..` traversal, NTFS Alternate Data Streams (`:`), and symlink / Windows `ReparsePoint` escapes.
2. **No Arbitrary Command Injection**: Subprocess execution must use whitelisted presets or fixed executable paths without shell string interpolation or arbitrary `command_args` injection.

## 2. Fail-Closed Execution & Error Propagation
1. **Strict Error Handling**: Scripts must enforce `$ErrorActionPreference = 'Stop'` (or `Set-StrictMode -Version Latest`) and must not silently swallow validation exceptions or non-zero child exit codes.
2. **Deleted File Handling**: `git diff` / `git ls-files` candidate collection must handle deleted files (`--diff-filter=ACMRT`) without aborting or dropping remaining modified files.
3. **Fallback Isolation**: Fallback model runs must be recorded explicitly and must never poison the primary model's `PASS` cache or silently pass master gates.
4. **Process Tree Cleanup**: Process timeouts must terminate the entire child process tree so orphaned daemons cannot linger.

## 3. Cache Key & Verdict Integrity
1. **Complete Cache Keys**: Audit cache keys must incorporate context bundle hash, manifest/profile hash, prompt hash, and engine script hash.
2. **No Verdict Downgrade**: Top-level `verdict: "FAIL"` or incomplete generation (`done_reason != "stop"`) must never be downgraded to `PASS` even when `findings` is empty.

## 4. False-Positive Prevention (Do NOT Flag)
- Intentional regex patterns inside dedicated sanitization or test scripts (`verify_sanitization.ps1`, `verify_commit_msg.ps1`, `tests/engine.Tests.ps1`).
- Standard non-interactive script invocations (`pwsh`/`powershell -NoProfile -NonInteractive -ExecutionPolicy Bypass -File <script>`).
- Intentional finding-queue lifecycle behaviors: `source_sha256`-bound waivers reopening a finding when the underlying file is modified, and routing non-blocking `P2`/`Info` advisories to `l4_advisory_findings.json`.

## 5. Severity Calibration (P0/P1 vs P2/Info)
1. **`P0` / `P1` (Blocking)**: Assign `P0` or `P1` ONLY when a concrete, reproducible failure scenario exists — such as command execution failure, auth/RBAC bypass, silent false `PASS`, data corruption, or an actual path escape outside the canonical repository root (including junction/symlink escapes on external or manifest-supplied paths).
2. **`P2` / `Info` (Non-Blocking Advisory)**: Classify theoretical defense-in-depth hardening without a concrete exploit or failure path in standard usage as **`P2`** or **`Info`** (routed to `l4_advisory_findings.json`). Examples include additional `ReparsePoint`/NTFS ADS (`:`) checks when a trusted input boundary or equivalent confinement control is already established, `git ls-files -z` quoting edge cases, archive-on-purge logging, or polling-window tuning. Never escalate speculative hardening to `P1` unless a concrete failure or escape path is demonstrated.
