package dev.acc;

import dev.acc.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;

/** Every read model the UI uses must execute (guards against SQL assembly mistakes in rarely-hit paths). */
class ReadModelSmokeTest extends IntegrationTestBase {
    @Autowired OverviewService overview;
    @Autowired ProjectService projects;
    @Autowired TaskService tasks;
    @Autowired AgentService agents;
    @Autowired ContextService context;
    @Autowired ApprovalService approvals;
    @Autowired ConflictService conflicts;
    @Autowired UsageService usage;

    @Test
    void allReadModelsExecute() {
        String key = uniqueKey();
        String pid = (String) projects.create(in("key", key, "name", "smoke")).get("id");
        assertThatCode(() -> {
            overview.overview();
            overview.events(null, null, null, null, null, null, 10);
            overview.events(0L, null, pid, null, null, "task%", 10);
            overview.search("smoke");
            projects.list();
            projects.get(key);
            tasks.list(Map.of());
            tasks.dependencyGraph(null);
            tasks.dependencyGraph(pid);
            agents.listAgents();
            agents.listSessions(pid, null, false, 10);
            context.list(pid, null, null, null, "x", null, false);
            context.decisions(null);
            context.handoffs(null, "OPEN");
            context.artifacts(pid);
            approvals.list("PENDING", null);
            conflicts.list(null, null);
            conflicts.activeReservations(null);
            usage.summary(null, 30);
            usage.summary(pid, 1);
            usage.skills();
            usage.skillExecutions(null);
        }).doesNotThrowAnyException();
    }
}
