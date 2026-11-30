package dev.acc.service;

import dev.acc.common.Db;
import dev.acc.common.Ids;
import dev.acc.common.In;
import dev.acc.security.Auth;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

/** Per-user saved filters; one default per route. Purely presentational (data access is still scoped server-side). */
@Service
public class SavedViewService {
    private final Db db;

    public SavedViewService(Db db) { this.db = db; }

    public List<Map<String, Object>> mine(String route) {
        return db.list("SELECT * FROM saved_view WHERE principal_id = ? AND (?::text IS NULL OR route = ?) ORDER BY is_default DESC, name",
                Auth.current().id(), route, route);
    }

    @Transactional
    public Map<String, Object> save(In in) {
        String me = Auth.current().id();
        boolean def = in.bool("isDefault", false);
        String route = in.req("route");
        if (def) db.update("UPDATE saved_view SET is_default = false WHERE principal_id = ? AND route = ?", me, route);
        db.update("""
                INSERT INTO saved_view(id, principal_id, name, route, query, is_default) VALUES (?,?,?,?,?::jsonb,?)
                ON CONFLICT (principal_id, name) DO UPDATE SET route = EXCLUDED.route, query = EXCLUDED.query, is_default = EXCLUDED.is_default""",
                Ids.next("viw"), me, in.req("name"), route, db.json(in.json("query") == null ? Map.of() : in.json("query")), def);
        return Map.of("views", mine(route));
    }

    @Transactional
    public void delete(String id) {
        db.update("DELETE FROM saved_view WHERE id = ? AND principal_id = ?", id, Auth.current().id());
    }
}
