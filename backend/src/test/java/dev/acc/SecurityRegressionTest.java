package dev.acc;

import dev.acc.security.Principal;
import dev.acc.security.TestAuth;
import dev.acc.service.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Regression tests for the phase-2 security review findings (docs/reports/security-review-phase2.md). */
class SecurityRegressionTest extends IntegrationTestBase {
    @Autowired ProjectService projects;
    @Autowired AgentService agents;
    @Autowired TaskService tasks;
    @Autowired RunService runs;
    @Autowired UsageService usage;
    @Autowired VerificationService verifications;

    String pid, agent, sess;

    @BeforeEach
    void fixture() {
        String key = uniqueKey();
        pid = (String) projects.create(in("key", key, "name", "sec " + key)).get("id");
        agent = (String) agents.registerAgent(in("provider", "codex", "name", "sec-" + key, "host", Map.of("hostname", "hs"))).get("agentId");
        sess = (String) agents.registerSession(in("agentId", agent, "projectId", pid, "providerSessionId", "s-" + key, "integrationLevel", "WRAPPER")).get("sessionId");
    }

    Map<String, Object> started(String type) {
        String t = (String) tasks.create(in("projectId", pid, "title", "t-" + System.nanoTime(), "status", "READY", "type", type)).get("id");
        Map<String, Object> c = as(TestAuth.AGENT, () -> tasks.claim(in("taskId", t, "agentId", agent, "sessionId", sess)));
        as(TestAuth.AGENT, () -> tasks.start(in("taskId", t, "leaseToken", c.get("leaseToken"))));
        return Map.of("id", t, "lease", c.get("leaseToken"), "run", c.get("runId"));
    }

    @Test
    void agentsCannotChangeGateDefiningFields() {
        var t = started("FEATURE");
        int v = db.scalar(Integer.class, "SELECT version FROM task WHERE id = ?", t.get("id"));
        for (Object[] kv : new Object[][]{{"type", "CHORE"}, {"requiresReview", false}, {"acceptanceCriteria", "anything"}, {"risk", "LOW"}})
            assertThat(code(() -> as(TestAuth.AGENT, () -> tasks.update((String) t.get("id"), in("version", v, kv[0], kv[1]))))).isEqualTo("FORBIDDEN");
        assertThat(tasks.update((String) t.get("id"), in("version", v, "type", "CHORE")).get("type")).as("humans may").isEqualTo("CHORE");
    }

    @Test
    void forgedObservedVerificationByTheExecutorDoesNotPassTheGate() {
        var t = started("FEATURE");
        as(TestAuth.AGENT, () -> tasks.complete(in("taskId", t.get("id"), "leaseToken", t.get("lease"))));
        var forged = as(TestAuth.AGENT, () -> verifications.record(in("taskId", t.get("id"), "kind", "TEST", "status", "PASSED", "provenance", "OBSERVED", "source", "ci")));
        assertThat(forged.get("selfVerified")).isEqualTo(true);
        assertThat(db.scalar(String.class, "SELECT status FROM task WHERE id = ?", t.get("id"))).isEqualTo("VERIFYING");
        as(TestAuth.CI, () -> verifications.record(in("taskId", t.get("id"), "kind", "TEST", "status", "PASSED", "provenance", "OBSERVED", "source", "ci")));
        assertThat(db.scalar(String.class, "SELECT status FROM task WHERE id = ?", t.get("id"))).isEqualTo("DONE");
    }

    @Test
    void negativeUsageCannotReduceSpend() {
        started("CHORE");
        assertThat(code(() -> usage.recordTokens(in("sessionId", sess, "model", "m", "inputTokens", -1_000_000_000L, "sourceRef", "neg1")))).isEqualTo("VALIDATION_ERROR");
        assertThat(code(() -> usage.recordTokens(in("sessionId", sess, "costAmount", "-500", "currency", "USD", "sourceRef", "neg2")))).isEqualTo("VALIDATION_ERROR");
    }

    @Test
    void agentsCannotLiftHumanStops() {
        var t = started("CHORE");
        tasks.stop((String) t.get("id"), "operator pause");
        runs.acknowledgeCancel((String) t.get("run"), "WRAPPER");
        assertThat(code(() -> as(TestAuth.AGENT, () -> tasks.resume((String) t.get("id"), "let me continue")))).isEqualTo("FORBIDDEN");
        assertThat(tasks.resume((String) t.get("id"), "ok").get("status")).isEqualTo("READY");
    }

    @Test
    void controlEndpointsRespectProjectScope() {
        var t = started("CHORE");
        tasks.stop((String) t.get("id"), "pause");
        String other = (String) projects.create(in("key", uniqueKey(), "name", "other")).get("id");
        Principal scopedOther = new Principal("usr_scoped_other", "AGENT", "other", "AGENT", other);
        TestAuth.as(scopedOther);
        assertThat(code(() -> runs.acknowledgeCancel((String) t.get("run"), "forged"))).isEqualTo("PROJECT_FORBIDDEN");
        assertThat(code(() -> runs.control(sess))).isEqualTo("PROJECT_FORBIDDEN");
        TestAuth.as(TestAuth.OPERATOR);
        assertThat(db.scalar(String.class, "SELECT status FROM task_run WHERE id = ?", t.get("run"))).isEqualTo("RUNNING");
        assertThat(code(() -> runs.recordGit(in("runId", t.get("run"), "baseCommit", "--output=/tmp/x")))).isEqualTo("VALIDATION_ERROR");
        assertThat(List.of(1)).isNotEmpty();
    }
}
