package dev.syncbridge.salesforce.adapter.persistence;

import dev.syncbridge.platform.api.SqlReader;
import dev.syncbridge.salesforce.api.GovernorReads;
import dev.syncbridge.salesforce.domain.ApiUsage;
import dev.syncbridge.salesforce.domain.GovernorPolicy;
import dev.syncbridge.salesforce.domain.GovernorState;
import dev.syncbridge.salesforce.domain.Lane;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Repository;

@Repository
class JdbcGovernorReads implements GovernorReads {

    private final SqlReader reader;

    JdbcGovernorReads(SqlReader reader) {
        this.reader = reader;
    }

    @Override
    public Map<String, Object> governor() {
        Map<String, Map<String, Object>> byLane = new LinkedHashMap<>();
        reader.sql("""
                SELECT lane, tokens, capacity, refill_per_second, share_percent, state, paused_until, observed_used,
                       observed_max, observed_at, now() AS db_now, version
                  FROM salesforce.api_budget ORDER BY lane""").list()
                .forEach(r -> byLane.put((String) r.get("lane"), r));
        Map<String, Object> global = byLane.getOrDefault("GLOBAL", Map.of());
        GovernorState state = GovernorState.valueOf((String) global.getOrDefault("state", "NORMAL"));
        int share = ((Number) global.getOrDefault("sharePercent", 50)).intValue();
        Instant pausedUntil = (Instant) global.get("pausedUntil");
        Instant now = (Instant) global.getOrDefault("dbNow", Instant.EPOCH);
        boolean pauseExpired = pausedUntil == null || !pausedUntil.isAfter(now);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("state", state.name());
        out.put("sharePercent", share);
        out.put("pausedUntil", pausedUntil);
        out.put("version", global.get("version")); // API-35 expectedVersion; ops shows it to admins only
        Object used = global.get("observedUsed");
        Object max = global.get("observedMax");
        Map<String, Object> observed = new LinkedHashMap<>();
        observed.put("used", used);
        observed.put("max", max);
        observed.put("at", global.get("observedAt"));
        if (used != null && max != null) {
            ApiUsage usage = new ApiUsage(((Number) used).intValue(), ((Number) max).intValue());
            observed.put("remainingOfShare",
                    (long) Math.max(0, GovernorPolicy.shareCalls(share, usage) - usage.used()));
            observed.put("remainingOfSharePercent",
                    Math.round(GovernorPolicy.remainingPercent(share, usage) * 10) / 10.0);
        }
        out.put("observed", observed);
        List<Map<String, Object>> lanes = new ArrayList<>();
        for (Lane lane : Lane.values()) {
            Map<String, Object> r = byLane.get(lane.name());
            if (r == null) {
                continue;
            }
            Map<String, Object> l = new LinkedHashMap<>();
            l.put("lane", lane.name());
            l.put("tokens", number(r.get("tokens")));
            l.put("capacity", number(r.get("capacity")));
            l.put("refillPerSecond", number(r.get("refillPerSecond")));
            l.put("acquiring", state.allows(lane, pauseExpired));
            lanes.add(l);
        }
        out.put("lanes", lanes);
        return out;
    }

    private static Object number(Object v) {
        return v instanceof BigDecimal b ? b.doubleValue() : v;
    }
}
