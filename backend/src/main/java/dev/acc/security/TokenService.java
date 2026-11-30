package dev.acc.security;

import dev.acc.common.ApiException;
import dev.acc.common.Db;
import dev.acc.common.Ids;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class TokenService {
    private static final Logger log = LoggerFactory.getLogger(TokenService.class);
    private final Db db;
    private final String bootstrapToken;
    private final String dataDir;
    private final Map<String, Principal> cache = new ConcurrentHashMap<>();

    public TokenService(Db db, @Value("${acc.bootstrap-token:}") String bootstrapToken,
                        @Value("${acc.data-dir:./data}") String dataDir) {
        this.db = db;
        this.bootstrapToken = bootstrapToken;
        this.dataDir = dataDir;
    }

    public static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public Optional<Principal> authenticate(String token) {
        if (token == null || token.isBlank()) return Optional.empty();
        String h = hash(token);
        Principal cached = cache.get(h);
        if (cached != null) return Optional.of(cached);
        Optional<Principal> p = db.one("""
                SELECT p.id, p.kind, p.name, p.role, t.project_scope, t.id AS token_id
                FROM api_token t JOIN principal p ON p.id = t.principal_id
                WHERE t.token_hash = ? AND t.revoked_at IS NULL""", h)
                .map(r -> {
                    db.update("UPDATE api_token SET last_used_at = now() WHERE id = ?", r.get("tokenId"));
                    String scope = (String) r.get("projectScope");
                    String role = (String) r.get("role");
                    java.util.Set<String> projects = null;
                    if (scope != null) projects = java.util.Set.of(scope);
                    else if (!"OPERATOR".equals(role)) {
                        // non-operators with explicit memberships only see those projects
                        var ms = db.list("SELECT project_id FROM project_member WHERE principal_id = ?", r.get("id"));
                        if (!ms.isEmpty()) projects = ms.stream().map(m -> (String) m.get("projectId")).collect(java.util.stream.Collectors.toUnmodifiableSet());
                    }
                    return new Principal((String) r.get("id"), (String) r.get("kind"), (String) r.get("name"), role, scope, projects);
                });
        p.ifPresent(x -> cache.put(h, x));
        return p;
    }

    /** Creates a principal (if needed) and a token. Returns the plaintext token exactly once. */
    @Transactional
    public Map<String, Object> issue(String kind, String name, String role, String projectScope, String label) {
        if (!List.of("HUMAN", "AGENT", "COLLECTOR").contains(kind)) throw ApiException.bad("invalid kind");
        if (!List.of("OPERATOR", "REVIEWER", "VIEWER", "AGENT").contains(role)) throw ApiException.bad("invalid role");
        if ("REVIEWER".equals(role) && !"HUMAN".equals(kind)) throw ApiException.bad("Only HUMAN principals may be reviewers");
        if (!"HUMAN".equals(kind) && "OPERATOR".equals(role))
            throw ApiException.bad("Only HUMAN principals may hold the OPERATOR role");
        String pid = db.one("SELECT id FROM principal WHERE kind = ? AND name = ?", kind, name)
                .map(r -> (String) r.get("id")).orElseGet(() -> {
                    String id = Ids.next("usr");
                    db.update("INSERT INTO principal(id, kind, name, role) VALUES (?,?,?,?)", id, kind, name, role);
                    return id;
                });
        String token = "acc_" + Ids.secret(24);
        return store(pid, token, projectScope, label);
    }

    private Map<String, Object> store(String principalId, String token, String scope, String label) {
        String tid = Ids.next("tok");
        db.update("INSERT INTO api_token(id, principal_id, token_hash, token_prefix, label, project_scope) VALUES (?,?,?,?,?,?)",
                tid, principalId, hash(token), token.substring(0, Math.min(8, token.length())), label, scope);
        return Map.of("tokenId", tid, "principalId", principalId, "token", token);
    }

    /** Membership or role changes must take effect immediately. */
    public void invalidateCache() { cache.clear(); }

    @Transactional
    public void revoke(String tokenId) {
        db.update("UPDATE api_token SET revoked_at = now() WHERE id = ?", tokenId);
        cache.clear();
    }

    public List<Map<String, Object>> list() {
        return db.list("""
                SELECT t.id, t.token_prefix, t.label, t.project_scope, t.created_at, t.last_used_at, t.revoked_at,
                       p.id AS principal_id, p.kind, p.name, p.role
                FROM api_token t JOIN principal p ON p.id = t.principal_id ORDER BY t.created_at DESC""");
    }

    /** First start: create an operator. Token comes from ACC_BOOTSTRAP_TOKEN or is generated into a 0600 file. */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void bootstrap() throws Exception {
        Integer ops = db.scalar(Integer.class, "SELECT count(*) FROM principal WHERE role = 'OPERATOR'");
        if (ops != null && ops > 0) return;
        String id = Ids.next("usr");
        db.update("INSERT INTO principal(id, kind, name, role) VALUES (?, 'HUMAN', 'admin', 'OPERATOR')", id);
        String token = bootstrapToken == null || bootstrapToken.isBlank() ? "acc_" + Ids.secret(24) : bootstrapToken;
        store(id, token, null, "bootstrap");
        if (bootstrapToken == null || bootstrapToken.isBlank()) {
            Path dir = Path.of(dataDir);
            Files.createDirectories(dir);
            Path f = dir.resolve("bootstrap-token");
            Files.writeString(f, token + "\n");
            try { Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-------")); } catch (UnsupportedOperationException ignored) {}
            log.warn("Bootstrap operator created. Token written to {} (not logged).", f.toAbsolutePath());
        } else {
            log.info("Bootstrap operator created from ACC_BOOTSTRAP_TOKEN.");
        }
    }
}
