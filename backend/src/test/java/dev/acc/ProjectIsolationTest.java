package dev.acc;

import dev.acc.security.Principal;
import dev.acc.security.TestAuth;
import dev.acc.security.TokenService;
import dev.acc.service.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** A principal scoped to project A must not observe or touch project B through any API path. */
class ProjectIsolationTest extends IntegrationTestBase {
    @Autowired ProjectService projects;
    @Autowired TaskService tasks;
    @Autowired AgentService agents;
    @Autowired ContextService context;
    @Autowired ApprovalService approvals;
    @Autowired OverviewService overview;
    @Autowired UsageService usage;
    @Autowired ConflictService conflicts;
    @Autowired TokenService tokens;

    String a, b, keyB, taskB, sessB, ctxB, aprB;
    Principal scopedA;

    @BeforeEach
    void data() {
        String ka = uniqueKey(), kb = uniqueKey();
        keyB = kb;
        a = (String) projects.create(in("key", ka, "name", "A")).get("id");
        b = (String) projects.create(in("key", kb, "name", "Secret B")).get("id");
        tasks.create(in("projectId", a, "title", "visible task"));
        taskB = (String) tasks.create(in("projectId", b, "title", "secret task of B")).get("id");
        String agentB = (String) agents.registerAgent(in("provider", "codex", "name", "only-in-b-" + kb, "host", Map.of("hostname", "hb"))).get("agentId");
        sessB = (String) agents.registerSession(in("agentId", agentB, "projectId", b, "providerSessionId", "sb-" + kb)).get("sessionId");
        ctxB = (String) context.upsert(in("scope", "PROJECT", "projectId", b, "title", "B customer knowledge", "body", "confidential")).get("id");
        aprB = (String) approvals.request(in("projectId", b, "title", "B approval")).get("id");
        usage.recordTokens(in("sessionId", sessB, "model", "m", "inputTokens", 10, "outputTokens", 1, "sourceRef", "iso-" + kb));
        scopedA = new Principal("usr_scoped", "AGENT", "scoped", "AGENT", a);
    }

    @Test
    void readsAreFiltered() {
        TestAuth.as(scopedA);
        assertThat(tasks.list(Map.of())).allMatch(t -> a.equals(t.get("projectId")));
        assertThat(projects.list()).extracting(p -> p.get("id")).containsExactly(a);
        assertThat(agents.listSessions(null, null, false, 500)).noneMatch(s -> b.equals(s.get("projectId")));
        assertThat(agents.listAgents()).noneMatch(x -> String.valueOf(x.get("name")).startsWith("only-in-b-"));
        assertThat(context.list(null, null, null, null, null, null, false)).noneMatch(c -> b.equals(c.get("projectId")));
        assertThat(context.decisions(null)).noneMatch(c -> b.equals(c.get("projectId")));
        assertThat(approvals.list(null, null)).noneMatch(x -> b.equals(x.get("projectId")));
        assertThat(conflicts.list(null, null)).noneMatch(x -> b.equals(x.get("projectId")));
        assertThat(overview.events(null, null, null, null, null, null, 1000)).noneMatch(e -> b.equals(e.get("projectId")));
        assertThat(overview.search(keyB)).isEmpty();
        assertThat(overview.search("secret")).isEmpty();
        Map<String, Object> ov = overview.overview();
        assertThat(ov.get("projects").toString()).doesNotContain("Secret B");
        assertThat(((Map<?, ?>) ov.get("counts")).get("projectsTotal")).isEqualTo(1L);
        assertThat(usage.summary(null, 30).get("byProject").toString()).doesNotContain(keyB);
    }

    @Test
    void directAccessIsRefused() {
        TestAuth.as(scopedA);
        assertThat(code(() -> tasks.get(taskB))).isEqualTo("PROJECT_FORBIDDEN");
        assertThat(code(() -> projects.get(keyB))).isEqualTo("PROJECT_FORBIDDEN");
        assertThat(code(() -> agents.getSession(sessB))).isEqualTo("PROJECT_FORBIDDEN");
        assertThat(code(() -> context.get(ctxB))).isEqualTo("PROJECT_FORBIDDEN");
        assertThat(code(() -> context.version(ctxB, 1))).isEqualTo("PROJECT_FORBIDDEN");
        assertThat(code(() -> approvals.get(aprB))).isEqualTo("PROJECT_FORBIDDEN");
        assertThat(code(() -> context.bundle(b, null, 5000, null))).isEqualTo("PROJECT_FORBIDDEN");
        assertThat(code(() -> tasks.available(b, null, 5))).isEqualTo("PROJECT_FORBIDDEN");
    }

    @Test
    void mutationsAndAttributionAreRefused() {
        TestAuth.as(scopedA);
        assertThat(code(() -> tasks.claim(in("taskId", taskB, "agentId", "agt_x")))).isIn("PROJECT_FORBIDDEN", "NOT_FOUND");
        assertThat(code(() -> tasks.transition(taskB, "READY", null, null))).isEqualTo("PROJECT_FORBIDDEN");
        assertThat(code(() -> agents.heartbeat(in("sessionId", sessB)))).isEqualTo("PROJECT_FORBIDDEN");
        assertThat(code(() -> usage.recordTokens(in("sessionId", sessB, "inputTokens", 99, "sourceRef", "x-" + keyB)))).isEqualTo("PROJECT_FORBIDDEN");
        assertThat(code(() -> context.upsert(in("scope", "PROJECT", "projectId", b, "title", "inject", "body", "x")))).isEqualTo("PROJECT_FORBIDDEN");
        assertThat(code(() -> conflicts.check(b, null, List.of("a")))).isEqualTo("PROJECT_FORBIDDEN");
        // a scoped agent's unmapped session is pinned to its own project
        String agentA = (String) agents.registerAgent(in("provider", "codex", "name", "scoped-agent", "host", Map.of("hostname", "ha"))).get("agentId");
        var s = agents.registerSession(in("agentId", agentA, "cwd", "/nowhere"));
        assertThat(s.get("projectId")).isEqualTo(a);
    }

    @Test
    void membershipRestrictsNonOperatorHumans() {
        var issued = tokens.issue("HUMAN", "reviewer-" + keyB, "REVIEWER", null, "test");
        projects.setMember(a, (String) issued.get("principalId"), "REVIEWER", true);
        tokens.invalidateCache();
        Principal p = tokens.authenticate((String) issued.get("token")).orElseThrow();
        assertThat(p.projects()).isEqualTo(Set.of(a));
        TestAuth.as(p);
        assertThat(code(() -> tasks.get(taskB))).isEqualTo("PROJECT_FORBIDDEN");
        TestAuth.as(TestAuth.OPERATOR);
        var op = tokens.issue("HUMAN", "op-" + keyB, "OPERATOR", null, "test");
        assertThat(tokens.authenticate((String) op.get("token")).orElseThrow().projects()).as("unscoped operator sees all").isNull();
    }
}
