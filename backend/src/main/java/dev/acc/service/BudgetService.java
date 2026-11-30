package dev.acc.service;

import com.fasterxml.jackson.databind.JsonNode;
import dev.acc.common.ApiException;
import dev.acc.common.Db;
import dev.acc.event.EventStore;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Budgets come from policy ("budget": {amount, currency, warnPct, hard}) at project level and task overrides.
 * spent = priced usage in the budget currency (PROVISIONAL + REPORTED); reserved = open reservations of RUNNING runs.
 * Unpriced usage and other currencies are NOT counted silently: they are reported as uncertainty.
 */
@Service
public class BudgetService {
    private final Db db;
    private final EventStore events;

    public BudgetService(Db db, EventStore events) {
        this.db = db;
        this.events = events;
    }

    public Map<String, Object> status(String scope, String scopeId, JsonNode budget) {
        Map<String, Object> s = new LinkedHashMap<>();
        if (budget == null || budget.isNull() || !budget.has("amount")) {
            s.put("configured", false);
            return s;
        }
        BigDecimal amount = new BigDecimal(budget.get("amount").asText());
        String currency = budget.path("currency").asText("USD");
        String col = "PROJECT".equals(scope) ? "project_id" : "task_id";
        Map<String, Object> u = db.one("SELECT coalesce(sum(cost_amount) FILTER (WHERE currency = ?), 0) AS spent," +
                " coalesce(sum(input_tokens + output_tokens + cache_read_tokens + cache_write_tokens) FILTER (WHERE cost_status = 'UNPRICED'), 0) AS unpriced_tokens," +
                " count(*) FILTER (WHERE cost_amount IS NOT NULL AND currency <> ?) AS other_currency_records" +
                " FROM token_usage WHERE " + col + " = ?", currency, currency, scopeId).orElseThrow();
        BigDecimal reserved = db.scalar(BigDecimal.class, "SELECT coalesce(sum(reserve_amount), 0) FROM task_run WHERE status = 'RUNNING' AND reserve_currency = ? AND " + col + " = ?",
                currency, scopeId);
        BigDecimal spent = (BigDecimal) u.get("spent");
        int warnPct = budget.path("warnPct").asInt(80);
        BigDecimal committed = spent.add(reserved == null ? BigDecimal.ZERO : reserved);
        double pct = amount.signum() == 0 ? 100 : committed.multiply(BigDecimal.valueOf(100)).divide(amount, 2, java.math.RoundingMode.HALF_UP).doubleValue();
        s.put("configured", true);
        s.put("amount", amount);
        s.put("currency", currency);
        s.put("hard", budget.path("hard").asBoolean(false));
        s.put("warnPct", warnPct);
        s.put("spent", spent);
        s.put("reserved", reserved);
        s.put("remaining", amount.subtract(committed));
        s.put("usedPct", pct);
        s.put("state", spent.compareTo(amount) >= 0 ? "EXCEEDED" : pct >= warnPct ? "WARNING" : "OK");
        // uncertainty is explicit: unpriced tokens / other currencies cannot be compared against this budget
        s.put("unpricedTokens", u.get("unpricedTokens"));
        s.put("otherCurrencyRecords", u.get("otherCurrencyRecords"));
        s.put("note", "Spent excludes unpriced usage and other currencies; in-flight requests and delayed usage reports can exceed a hard limit before it is enforced.");
        return s;
    }

    /** Pre-start check: refuses a new run whose reservation would exceed a hard budget. */
    public void checkReserve(String scope, String scopeId, JsonNode budget, BigDecimal reserve, String reserveCurrency) {
        Map<String, Object> s = status(scope, scopeId, budget);
        if (!Boolean.TRUE.equals(s.get("configured"))) return;
        boolean hard = Boolean.TRUE.equals(s.get("hard"));
        BigDecimal remaining = (BigDecimal) s.get("remaining");
        BigDecimal need = reserve != null && reserveCurrency != null && reserveCurrency.equals(s.get("currency")) ? reserve : BigDecimal.ZERO;
        if (hard && remaining.subtract(need).signum() < 0)
            throw ApiException.conflict("BUDGET_EXCEEDED", scope + " budget would be exceeded (remaining " + remaining + " " + s.get("currency")
                    + ", reservation " + need + ")", Map.of("budget", s));
    }

    public void warnOnce(String projectId, String taskId, String scope, Map<String, Object> s) {
        if (!"WARNING".equals(s.get("state")) && !"EXCEEDED".equals(s.get("state"))) return;
        String type = "EXCEEDED".equals(s.get("state")) ? "budget.exceeded" : "budget.warning";
        Boolean seen = db.scalar(Boolean.class, "SELECT EXISTS(SELECT 1 FROM event WHERE event_type = ? AND project_id IS NOT DISTINCT FROM ? AND task_id IS NOT DISTINCT FROM ? AND received_at > now() - interval '1 day')",
                type, projectId, taskId);
        if (!Boolean.TRUE.equals(seen))
            events.record(type, projectId, null, null, taskId, Map.of("scope", scope, "usedPct", s.get("usedPct"), "spent", s.get("spent"), "amount", s.get("amount"), "currency", s.get("currency")));
    }
}
