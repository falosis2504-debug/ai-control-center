package dev.acc.service;

import dev.acc.common.Db;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class SettingsService {
    private final Db db;

    public SettingsService(Db db) { this.db = db; }

    public int intValue(String key, int def) {
        String v = db.scalar(String.class, "SELECT value FROM app_setting WHERE key = ?", key);
        try { return v == null ? def : Integer.parseInt(v.trim()); } catch (NumberFormatException e) { return def; }
    }

    public String value(String key) {
        return db.scalar(String.class, "SELECT value FROM app_setting WHERE key = ?", key);
    }

    public Map<String, String> all() {
        Map<String, String> m = new LinkedHashMap<>();
        db.list("SELECT key, value FROM app_setting ORDER BY key").forEach(r -> m.put((String) r.get("key"), (String) r.get("value")));
        return m;
    }

    public void put(String key, String value) {
        db.update("INSERT INTO app_setting(key, value) VALUES (?, ?) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value", key, value);
    }

    public int staleSeconds() { return intValue("heartbeat.stale.seconds", 90); }
    public int unknownSeconds() { return intValue("heartbeat.unknown.seconds", 300); }
    public int leaseTtlSeconds() { return intValue("lease.ttl.seconds", 900); }
}
