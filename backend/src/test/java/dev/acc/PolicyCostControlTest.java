package dev.acc;

import dev.acc.security.TestAuth;
import dev.acc.service.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Budgets, limits, pricing, cancellation delivery, resume, escalation and supply-chain trust. */
class PolicyCostControlTest extends IntegrationTestBase {
    @Autowired ProjectService projects;
    @Autowired AgentService agents;
    @Autowired TaskService tasks;
    @Autowired RunService runs;
    @Autowired PolicyService policies;
    @Autowired PriceService prices;
    @Autowired UsageService usage;
    @Autowired ProvenanceService provenance;
    @Autowired ApprovalService approvals;

    String pid, key, agentW, sessW, agentM, sessM, model;

    @BeforeEach
    void fixture() {
        key = uniqueKey();
        model = "test-model-" + key.toLowerCase();
        pid = (String) projects.create(in("key", key, "name", "cost " + key)).get("id");
        // a wrapper-controlled session (enforceable) and a manual one (observe-only)
        agentW = (String) agents.registerAgent(in("provider", "codex", "name", "w-" + key, "model", model, "host", Map.of("hostname", "hw"))).get("agentId");
        sessW = (String) agents.registerSession(in("agentId", agentW, "projectId", pid, "providerSessionId", "w-" + key, "integrationLevel", "WRAPPER")).get("sessionId");
        agentM = (String) agents.registerAgent(in("provider", "generic", "name", "m-" + key, "host", Map.of("hostname", "hm"))).get("agentId");
        sessM = (String) agents.registerSession(in("agentId", agentM, "projectId", pid, "providerSessionId", "m-" + key)).get("sessionId");
        prices.add(in("model", model, "currency", "USD", "inputPerMtok", "10", "outputPerMtok", "30", "version", "test-2026-11", "effectiveFrom", "2020-01-01T00:00:00Z"));
    }

    String chore(String title, Object... extra) {
        Object[] base = {"projectId", pid, "title", title, "status", "READY", "type", "CHORE"};
        Object[] all = new Object[base.length + extra.length];
        System.arraycopy(base, 0, all, 0, base.length);
        System.arraycopy(extra, 0, all, base.length, extra.length);
        return (String) tasks.create(in(all)).get("id");
    }

    Map<String, Object> claim(String t, String agent, String sess) {
        return as(TestAuth.AGENT, () -> tasks.claim(in("taskId", t, "agentId", agent, "sessionId", sess)));
    }

    void policy(Map<String, Object> body) { policies.publish("PROJECT", pid, om.valueToTree(body), "test"); }

    @Test
    void usageIsPricedByVersionDedupedAndAttributedToTheRun() {
        String t = chore("priced");
        Map<String, Object> c = claim(t, agentW, sessW);
        String runId = (String) c.get("runId");
        var rec = in("sessionId", sessW, "model", model, "inputTokens", 1_000_000, "outputTokens", 100_000, "sourceRef", "u1-" + key, "provenance", "OBSERVED");
        usage.recordTokens(rec);
        assertThat(usage.recordTokens(rec).get("duplicates")).as("replayed usage is not double counted").isEqualTo(1);
        var row = db.one("SELECT * FROM token_usage WHERE source_ref = ?", "u1-" + key).orElseThrow();
        assertThat(row.get("runId")).isEqualTo(runId);
        assertThat(row.get("taskId")).isEqualTo(t);
        assertThat((BigDecimal) row.get("costAmount")).isEqualByComparingTo("13.000000");   // 1M*10 + 0.1M*30 per Mtok
        assertThat(row.get("currency")).isEqualTo("USD");
        assertThat(row.get("costStatus")).isEqualTo("PROVISIONAL");
        assertThat(row.get("priceId")).isNotNull();
        // unknown model: never shown as zero
        usage.recordTokens(in("sessionId", sessW, "model", "no-price-model", "inputTokens", 5, "sourceRef", "u2-" + key));
        var unpriced = db.one("SELECT * FROM token_usage WHERE source_ref = ?", "u2-" + key).orElseThrow();
        assertThat(unpriced.get("costAmount")).isNull();
        assertThat(unpriced.get("costStatus")).isEqualTo("UNPRICED");
    }

    @Test
    void concurrencyAttemptAndModelLimitsAreEnforcedAtStart() {
        policy(Map.of("limits", Map.of("maxConcurrentRuns", 1, "maxAttempts", 1),
                "models", Map.of("byRisk", Map.of("HIGH", List.of("strong-*")), "fallback", List.of("strong-model"))));
        String a = chore("a"), b = chore("b");
        claim(a, agentW, sessW);
        assertThat(code(() -> claim(b, agentM, sessM))).isEqualTo("CONCURRENCY_LIMIT");
        String risky = chore("risky", "risk", "HIGH");
        tasks.transition(a, "READY", "free the slot", null);
        assertThat(code(() -> claim(risky, agentW, sessW))).isEqualTo("MODEL_NOT_ALLOWED");
        // attempt limit: one failed attempt exhausts maxAttempts=1
        String tok = (String) claim(b, agentM, sessM).get("leaseToken");
        as(TestAuth.AGENT, () -> tasks.start(in("taskId", b, "leaseToken", tok)));
        as(TestAuth.AGENT, () -> tasks.fail(in("taskId", b, "leaseToken", tok, "reason", "boom")));
        tasks.retry(b, null);
        assertThat(code(() -> claim(b, agentM, sessM))).isEqualTo("RETRY_LIMIT");
    }

    @Test
    void hardBudgetBlocksNewAttemptsAndCancelsRunningOnes() {
        policy(Map.of("budget", Map.of("amount", 5, "currency", "USD", "warnPct", 50, "hard", true),
                "limits", Map.of("runReserve", Map.of("amount", 1, "currency", "USD"))));
        String t = chore("spender");
        String run = (String) claim(t, agentW, sessW).get("runId");
        assertThat(agents.heartbeat(in("sessionId", sessW)).get("control").toString()).contains("cancel=false");
        usage.recordTokens(in("sessionId", sessW, "model", model, "inputTokens", 600_000, "sourceRef", "b1-" + key));   // $6 > $5
        var r = db.one("SELECT * FROM task_run WHERE id = ?", run).orElseThrow();
        assertThat(r.get("cancelRequestedAt")).isNotNull();
        assertThat((String) r.get("cancelReason")).contains("PROJECT_BUDGET_EXCEEDED");
        assertThat(r.get("status")).as("not cancelled until the executor confirms").isEqualTo("RUNNING");
        // the control signal reaches the wrapper via heartbeat; the wrapper acknowledges after killing the process
        assertThat(agents.heartbeat(in("sessionId", sessW)).get("control").toString()).contains("cancel=true");
        runs.acknowledgeCancel(run, "WRAPPER");
        assertThat(db.scalar(String.class, "SELECT status FROM task_run WHERE id = ?", run)).isEqualTo("CANCELLED");
        assertThat(db.scalar(Integer.class, "SELECT count(*) FROM event WHERE event_type = 'budget.exceeded' AND project_id = ?", pid)).isEqualTo(1);
        String other = chore("next");
        assertThat(code(() -> claim(other, agentM, sessM))).isEqualTo("BUDGET_EXCEEDED");
    }

    @Test
    void stopIsAcknowledgedOnlyWhenObservedAndResumeCarriesContext() {
        String t = chore("pause me", "checklist", List.of("step 1", "step 2"), "acceptanceCriteria", "both steps verified");
        Map<String, Object> c = claim(t, agentM, sessM);   // observe-only executor
        assertThat(c.get("controlLevel")).isEqualTo("OBSERVE_ONLY");
        as(TestAuth.AGENT, () -> tasks.start(in("taskId", t, "leaseToken", c.get("leaseToken"))));
        as(TestAuth.AGENT, () -> tasks.progress(in("taskId", t, "leaseToken", c.get("leaseToken"), "checklistDone", List.of("step 1"),
                "note", "used token sk-ant-api03-SECRETSECRETSECRET123")));
        var stopped = tasks.stop(t, "operator pause");
        assertThat(stopped.get("status")).isEqualTo("BLOCKED");
        assertThat(((Map<?, ?>) stopped.get("controls")).get("stopEnforced")).isEqualTo(false);
        // fenced: the stopped agent can no longer write
        assertThat(code(() -> as(TestAuth.AGENT, () -> tasks.progress(in("taskId", t, "leaseToken", c.get("leaseToken")))))).isEqualTo("LEASE_LOST");
        // resume is refused until the stop is confirmed (here: the observe-only session ends)
        assertThat(code(() -> tasks.resume(t, "go on"))).isEqualTo("STOP_NOT_CONFIRMED");
        agents.close(in("sessionId", sessM, "reason", "CLOSED"));
        assertThat(db.scalar(String.class, "SELECT status FROM task_run WHERE task_id = ? AND attempt_no = 1", t)).isEqualTo("CANCELLED");
        tasks.resume(t, "go on");
        String sess2 = (String) agents.registerSession(in("agentId", agentW, "projectId", pid, "providerSessionId", "w2-" + key, "integrationLevel", "WRAPPER")).get("sessionId");
        Map<String, Object> c2 = claim(t, agentW, sess2);
        Map<?, ?> ctx = om.convertValue(c2.get("resumeContext"), Map.class);
        assertThat(ctx).isNotNull();
        assertThat(ctx.get("acceptanceCriteria")).isEqualTo("both steps verified");
        assertThat(ctx.get("remaining").toString()).contains("step 2");
        assertThat(ctx.get("done").toString()).contains("step 1");
        assertThat(ctx.toString()).contains("permissions").contains("completionRequirements").doesNotContain("SECRETSECRET");
        assertThat(db.scalar(String.class, "SELECT resume_of FROM task_run WHERE task_id = ? AND attempt_no = 2", t)).isNotNull();
    }

    @Test
    void cancelRequestIsDeliveredToControlledExecutorsAndToolCapRequestsCancel() {
        policy(Map.of("limits", Map.of("maxToolCalls", 2)));
        String t = chore("chatty");
        String run = (String) claim(t, agentW, sessW).get("runId");
        agents.activity(in("sessionId", sessW, "category", "TOOL", "message", "Bash: ls"));
        assertThat(db.scalar(java.sql.Timestamp.class, "SELECT cancel_requested_at FROM task_run WHERE id = ?", run)).isNull();
        agents.activity(in("sessionId", sessW, "category", "TOOL", "message", "Bash: ls"));
        var control = runs.control(sessW);
        assertThat(control.get("cancel")).isEqualTo(true);
        assertThat(String.valueOf(control.get("reason"))).contains("TOOL_CALL_LIMIT");
        assertThat(control.get("commandRules")).isNotNull();
        tasks.cancel(t, "enough");
        assertThat(db.scalar(String.class, "SELECT status FROM task WHERE id = ?", t)).isEqualTo("CANCELLED");
        assertThat(db.scalar(String.class, "SELECT status FROM task_run WHERE id = ?", run)).as("still running until confirmed").isEqualTo("RUNNING");
        agents.close(in("sessionId", sessW, "reason", "CANCELLED", "exitCode", 143));
        assertThat(db.scalar(String.class, "SELECT status FROM task_run WHERE id = ?", run)).isEqualTo("CANCELLED");
        assertThat(db.scalar(String.class, "SELECT cancel_ack_source FROM task_run WHERE id = ?", run)).contains("session-ended");
    }

    @Test
    void repeatedFailuresEscalateToTheOwner() {
        policy(Map.of("limits", Map.of("failuresBeforeEscalation", 2, "maxAttempts", 5)));
        String t = chore("flaky", "ownerId", TestAuth.OPERATOR.id());
        for (int i = 0; i < 2; i++) {
            String tok = (String) claim(t, agentW, sessW).get("leaseToken");
            as(TestAuth.AGENT, () -> tasks.start(in("taskId", t, "leaseToken", tok)));
            as(TestAuth.AGENT, () -> tasks.fail(in("taskId", t, "leaseToken", tok, "reason", "boom")));
            if (i == 0) tasks.retry(t, null);
        }
        var task = tasks.get(t);
        assertThat(task.get("status")).isEqualTo("FAILED");   // escalation does not overwrite a terminal-ish FAILED until retried
        tasks.retry(t, null);
        String tok = (String) claim(t, agentW, sessW).get("leaseToken");
        as(TestAuth.AGENT, () -> tasks.start(in("taskId", t, "leaseToken", tok)));
        agents.close(in("sessionId", sessW, "reason", "PROCESS_EXITED"));    // crash counts as a failed attempt
        tasks.escalateIfNeeded(t);
        var after = tasks.get(t);
        assertThat(after.get("status")).isEqualTo("BLOCKED");
        assertThat(String.valueOf(after.get("blocker"))).contains("ESCALATED");
        assertThat(after.get("assigneeType")).isEqualTo("HUMAN");
        assertThat(approvals.list("PENDING", pid)).anyMatch(a -> String.valueOf(a.get("title")).contains("Repeated failures"));
    }

    @Test
    void onlyOperatorsPublishPolicyAndRulesAreValidated() {
        assertThat(code(() -> as(TestAuth.AGENT, () -> policies.publish("PROJECT", pid, om.valueToTree(Map.of("limits", Map.of("maxAttempts", 99))), "agent tries"))))
                .isEqualTo("FORBIDDEN");
        var badRegex = om.valueToTree(Map.of("commandRules", List.of(Map.of("id", "x", "pattern", "([", "action", "DENY"))));
        assertThat(code(() -> policies.publish("PROJECT", pid, badRegex, "bad"))).isEqualTo("VALIDATION_ERROR");
        var sneaky = in("projectId", pid, "title", "sneaky", "policyOverrides", Map.of("taskBudget", Map.of("amount", 1e6, "currency", "USD")));
        assertThat(code(() -> as(TestAuth.AGENT, () -> tasks.create(sneaky)))).isEqualTo("FORBIDDEN");
        var v1 = policies.publish("PROJECT", pid, om.valueToTree(Map.of("limits", Map.of("maxAttempts", 4))), "v1");
        var v2 = policies.publish("PROJECT", pid, om.valueToTree(Map.of("limits", Map.of("maxAttempts", 6))), "v2");
        assertThat(v2.get("version")).isEqualTo(((Integer) v1.get("version")) + 1);
        String t = chore("snap");
        claim(t, agentW, sessW);
        var run = db.one("SELECT * FROM task_run WHERE task_id = ?", t).orElseThrow();
        assertThat(run.get("policyRefs").toString()).contains("\"project\":" + v2.get("version"));
        assertThat(run.get("effectivePolicy").toString()).contains("\"maxAttempts\":6");
    }

    @Test
    void changedExtensionsLoseTrustAndAgentsCannotSelfVerifySources() {
        String name = "skill-" + key;
        provenance.reportExtensions(in("items", List.of(Map.of("kind", "SKILL", "name", name, "contentHash", "h1", "version", "1"))));
        String id = db.scalar(String.class, "SELECT id FROM skill_registry WHERE name = ?", name);
        provenance.setTrust(id, "APPROVED");
        provenance.reportExtensions(in("items", List.of(Map.of("kind", "SKILL", "name", name, "contentHash", "h1"))));
        assertThat(db.scalar(String.class, "SELECT trust_status FROM skill_registry WHERE id = ?", id)).isEqualTo("APPROVED");
        provenance.reportExtensions(in("items", List.of(Map.of("kind", "SKILL", "name", name, "contentHash", "h2-tampered"))));
        assertThat(db.scalar(String.class, "SELECT trust_status FROM skill_registry WHERE id = ?", id)).isEqualTo("UNREVIEWED");
        assertThat(code(() -> as(TestAuth.AGENT, () -> provenance.setTrust(id, "APPROVED")))).isEqualTo("FORBIDDEN");
        String t = chore("sourced");
        var src = as(TestAuth.AGENT, () -> provenance.recordSource(in("taskId", t, "kind", "OFFICIAL_DOC", "ref", "https://example.org/spec", "verification", "VERIFIED")));
        assertThat(src.get("verification")).as("agent claims are downgraded").isEqualTo("AI_STATEMENT");
    }
}
