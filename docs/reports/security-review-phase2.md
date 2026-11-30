# Security review — phase 2 changes (b604f51..ebf027a)

Method: `security-review` skill (diff against the phase-1 baseline), traced along trust boundaries: agent token vs human,
project scope, completion-gate integrity, budget integrity, executor control. Findings with confidence ≥ 0.8; all fixed in
commit "Security review fixes" with regression tests in `SecurityRegressionTest` (5 tests).

# Vuln 1: Authorization bypass of the completion gate: `TaskService.java` (update)
* Severity: High · Confidence 0.9 · Category: `authorization_bypass`
* Description: `PATCH /tasks/{id}` allowed any write principal (incl. AGENT tokens) to change `type`, `requiresReview`, `acceptanceCriteria`, `risk`. The task type selects the required checks (`policy.completion`).
* Exploit: an agent sets FEATURE→CHORE and `requiresReview=false`, then `complete_task` → DONE without any test or human review.
* Fix: these fields are human-only (`FORBIDDEN` for agents).

# Vuln 2: Self-certified verification: `VerificationService.java` (record)
* Severity: High · Confidence 0.9 · Category: `authorization_bypass`
* Description: only `source == "agent"` was downgraded to REPORTED; `source: "ci", provenance: "OBSERVED"` from the executing agent's token counted as an observed pass.
* Exploit: the agent posts a forged PASSED TEST and its own task reaches DONE/REVIEW.
* Fix: every verification records `self_verified` (agent principal that executed an attempt of the task). Global policy v2 sets `completion.allowSelfVerification=false`, so such results never satisfy requirements; an independent CI/collector token or a human must verify. Projects can opt in explicitly (audited policy change).

# Vuln 3: Budget bypass with negative usage: `UsageService.java` (recordTokens)
* Severity: Medium · Confidence 0.9 · Category: `business_logic`
* Description: negative token counts / `costAmount` were accepted and reduced `spent`.
* Exploit: `report_token_usage {inputTokens: -1e9}` → negative cost → hard budget never trips.
* Fix: negative values rejected (`VALIDATION_ERROR`).

# Vuln 4: Agent can lift human stops/escalations: `TaskService.java` (resume)
* Severity: Medium · Confidence 0.85 · Category: `privilege_escalation`
* Description: `POST /tasks/{id}/resume` required only write access.
* Exploit: after escalation ("decide: 2 consecutive failed attempts") or a policy stop, the agent resumes and re-claims.
* Fix: resume requires a human owner or operator.

# Vuln 5: Missing project check on executor control: `RunService.java` (acknowledgeCancel / control)
* Severity: Medium · Confidence 0.8 · Category: `idor`
* Description: `acknowledge_control {runId}` and `get_run_control {sessionId}` did not check the caller's project scope.
* Exploit: a token scoped to customer B marks customer A's running attempt CANCELLED (lease released) or reads its control/policy data.
* Fix: `Auth.checkProject` on both paths. Additionally commit ids in `record_git` must be hex (they are later passed to `git show` on other workstations by `acc deps`).

Reviewed without findings ≥ 0.8: SQL assembly with `Auth.scope()` (ids validated against `^prj_[0-9a-z]{20}$` before inlining), SSE per-subscriber filtering, policy publishing (operator-only, regex validated), price/settlement/trust endpoints (operator-only), extension inventory (no secret values sent; env var names only), saved views (owner-scoped delete), hook command rules (server regex evaluated locally; fail-open on cancel only, cached rules keep applying offline).

Residual (documented, not vulnerabilities): legacy unscoped AGENT tokens see all projects (issue project-scoped tokens); the global extension registry is writable by any agent (trust resets to UNREVIEWED, never escalates); verification by `acc verify` on a shared workstation token is self-verification by design and does not count by default.
