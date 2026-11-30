package dev.acc.service;

import dev.acc.common.ApiException;
import dev.acc.common.Db;
import dev.acc.common.Ids;
import dev.acc.common.In;
import dev.acc.security.Auth;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Versioned price book. A price applies from effective_from; lookups use the usage timestamp, so history stays correct. */
@Service
public class PriceService {
    private final Db db;
    private final AuditService audit;

    public PriceService(Db db, AuditService audit) {
        this.db = db;
        this.audit = audit;
    }

    public record Priced(BigDecimal amount, String currency, String priceId) {}

    /** Exact model match wins over prefix patterns ("claude-opus-*"); latest effective_from <= at. */
    public Optional<Map<String, Object>> lookup(String provider, String model, Instant at) {
        if (model == null) return Optional.empty();
        return db.one("""
                SELECT * FROM price_book
                WHERE effective_from <= ? AND (provider_id IS NULL OR provider_id = ?)
                  AND (model = ? OR (right(model, 1) = '*' AND ? LIKE replace(left(model, length(model) - 1), '_', '\\_') || '%'))
                ORDER BY (model = ?) DESC, length(model) DESC, effective_from DESC LIMIT 1""",
                Timestamp.from(at), provider, model, model, model);
    }

    public Optional<Priced> price(String provider, String model, Instant at, long in, long out, long cr, long cw) {
        return lookup(provider, model, at).map(p -> {
            BigDecimal c = ((BigDecimal) p.get("inputPerMtok")).multiply(BigDecimal.valueOf(in))
                    .add(((BigDecimal) p.get("outputPerMtok")).multiply(BigDecimal.valueOf(out)));
            if (p.get("cacheReadPerMtok") != null) c = c.add(((BigDecimal) p.get("cacheReadPerMtok")).multiply(BigDecimal.valueOf(cr)));
            if (p.get("cacheWritePerMtok") != null) c = c.add(((BigDecimal) p.get("cacheWritePerMtok")).multiply(BigDecimal.valueOf(cw)));
            return new Priced(c.divide(BigDecimal.valueOf(1_000_000), 6, RoundingMode.HALF_UP), (String) p.get("currency"), (String) p.get("id"));
        });
    }

    @Transactional
    public Map<String, Object> add(In in) {
        var me = Auth.requireOperator();
        String id = Ids.next("prc");
        String currency = in.str("currency", "USD").toUpperCase();
        if (!currency.matches("[A-Z]{3}")) throw ApiException.bad("currency must be ISO-4217 (e.g. USD)");
        db.update("""
                INSERT INTO price_book(id, provider_id, model, currency, input_per_mtok, output_per_mtok, cache_read_per_mtok,
                  cache_write_per_mtok, effective_from, version, source, created_by)
                VALUES (?,?,?,?,?::numeric,?::numeric,?::numeric,?::numeric,?::timestamptz,?,?,?)""",
                id, in.str("provider"), in.req("model"), currency, in.req("inputPerMtok"), in.req("outputPerMtok"),
                in.str("cacheReadPerMtok"), in.str("cacheWritePerMtok"), in.str("effectiveFrom", Instant.now().toString()),
                in.req("version"), in.str("source"), me.id());
        audit.record("price.add", "price", id, null, null, Map.of("model", in.str("model"), "version", in.str("version"), "currency", currency));
        return db.one("SELECT * FROM price_book WHERE id = ?", id).orElseThrow();
    }

    public List<Map<String, Object>> list() {
        return db.list("SELECT * FROM price_book ORDER BY model, effective_from DESC");
    }
}
