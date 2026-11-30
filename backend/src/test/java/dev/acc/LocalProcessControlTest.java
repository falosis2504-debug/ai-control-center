package dev.acc;

import dev.acc.security.TestAuth;
import dev.acc.service.AgentService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

class LocalProcessControlTest extends IntegrationTestBase {
    @Autowired AgentService agents;

    @Test void stopIsOperatorOnlyBoundToOneProcessAndExpires() {
        String sid = (String) agents.registerSession(in("provider", "codex", "name", uniqueKey(),
                "integrationLevel", "PROCESS")).get("sessionId");
        String first = "1".repeat(64);
        String second = "2".repeat(64);
        var beat = in("sessionId", sid, "processIdentity", first, "processAlive", true);
        assertThat(agents.heartbeat(beat).get("stopProcess")).isEqualTo("");
        assertThat(as(TestAuth.AGENT, () -> code(() -> agents.requestProcessStop(sid, first)))).isEqualTo("FORBIDDEN");
        agents.requestProcessStop(sid, first);
        assertThat(agents.heartbeat(beat).get("stopProcess")).isEqualTo(first);
        assertThat(agents.requireSession(sid).get("status")).isEqualTo("ACTIVE");
        db.update("UPDATE agent_session SET stop_requested_at = now() - interval '3 minutes' WHERE id = ?", sid);
        assertThat(agents.heartbeat(beat).get("stopProcess")).isEqualTo("");
        agents.requestProcessStop(sid, first);
        assertThat(agents.heartbeat(in("sessionId", sid, "processIdentity", second)).get("stopProcess")).isEqualTo("");
        assertThat(agents.requireSession(sid).get("stopRequestedAt")).isNull();
    }
}
