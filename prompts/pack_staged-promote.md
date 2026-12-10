# Rule Pack: Two-Stage Staged Promote Gate

> Extracted from staging-isolation governance. Prevents direct unverified corruption of canonical files.

## Mandatory Promotion Workflow
1. **Isolate Drafts & Large Edits**: Stage multi-file refactors, generated specs, or risky patches in a temporary/feature branch or staging directory first; never overwrite canonical baselines unverified.
2. **Deterministic Gate First**: Require L0 build/lint/sanitization checks (`Exit Code 0`) and zero `OPEN` items in the finding queue before merging or promoting.
3. **Atomic Handoff**: Only promote artifacts that match the exact verified state (same hash/commit) after all gates pass.
4. **Preserve Audit Evidence Until Final Pass**: Never delete temporary audit reports, logs, or extracted scratch artifacts before all follow-up patches and final re-verification (`PASS`) are completely finished; clean them up only as the final step.
