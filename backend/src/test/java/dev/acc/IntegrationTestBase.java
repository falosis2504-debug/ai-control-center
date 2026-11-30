package dev.acc;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.acc.common.ApiException;
import dev.acc.common.Db;
import dev.acc.common.In;
import dev.acc.security.TestAuth;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.Map;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** Real PostgreSQL 16 (embedded binaries) + Flyway, shared by all tests. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"acc.liveness.interval-ms=3600000", "acc.data-dir=target/test-data"})
public abstract class IntegrationTestBase {
    static final EmbeddedPostgres PG;

    static {
        try {
            PG = EmbeddedPostgres.builder().start();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> PG.getJdbcUrl("postgres", "postgres"));
        r.add("spring.datasource.username", () -> "postgres");
        r.add("spring.datasource.password", () -> "postgres");
    }

    @Autowired protected Db db;
    @Autowired protected ObjectMapper om;

    @BeforeEach void asOperator() {
        // test principals exist as real rows (owners/reviewers reference principal ids)
        for (var p : java.util.List.of(TestAuth.OPERATOR, TestAuth.AGENT, TestAuth.AGENT_AS_OPERATOR, TestAuth.CI))
            db.update("INSERT INTO principal(id, kind, name, role) VALUES (?,?,?,?) ON CONFLICT (id) DO NOTHING", p.id(), p.kind(), p.name(),
                    "OPERATOR".equals(p.role()) && !"HUMAN".equals(p.kind()) ? "AGENT" : p.role());
        TestAuth.as(TestAuth.OPERATOR);
    }
    @AfterEach void clearAuth() { TestAuth.clear(); }

    protected In in(Object... kv) {
        var n = om.createObjectNode();
        for (int i = 0; i < kv.length; i += 2) n.set((String) kv[i], om.valueToTree(kv[i + 1]));
        return In.of(n);
    }

    protected static String code(Runnable r) {
        ApiException e = catchThrowableOfType(ApiException.class, r::run);
        assertThat(e).as("expected ApiException").isNotNull();
        return e.code();
    }

    protected static <T> T as(dev.acc.security.Principal p, Supplier<T> s) {
        TestAuth.as(p);
        try { return s.get(); } finally { TestAuth.as(TestAuth.OPERATOR); }
    }

    @SuppressWarnings("unchecked")
    protected static <T> T get(Map<String, Object> m, String k) { return (T) m.get(k); }

    protected static int seq = 0;
    protected static String uniqueKey() { return "T" + (System.nanoTime() % 100000000L) + (seq++ % 10); }
}
