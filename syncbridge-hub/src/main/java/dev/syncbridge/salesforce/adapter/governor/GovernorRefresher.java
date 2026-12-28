package dev.syncbridge.salesforce.adapter.governor;

import dev.syncbridge.platform.api.LeaseService;
import dev.syncbridge.salesforce.adapter.http.SalesforceRestClient;
import dev.syncbridge.salesforce.domain.ApiUsage;
import dev.syncbridge.salesforce.port.ApiGovernor;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * {@code governor-refresh} (lease): reads {@code /limits} so the governor sees the org's usage even when no write is
 * flowing, which is how {@code WRITES_PAUSED} and {@code LIVE_ONLY} end (docs/13 §4.4). It does not call during an
 * unexpired {@code LIMIT_PAUSED}.
 */
public class GovernorRefresher {

    private static final Logger log = LoggerFactory.getLogger(GovernorRefresher.class);
    private final SalesforceRestClient rest;
    private final ApiGovernor governor;
    private final LeaseService leases;
    private final Duration leaseTtl;
    /** ALR-20: percent of the 24-hour event delivery allocation used, NaN until a refresh has read it. */
    private volatile double deliveriesUsedPercent = Double.NaN;

    public GovernorRefresher(SalesforceRestClient rest, ApiGovernor governor, LeaseService leases,
                             Duration leaseTtl) {
        this.rest = rest;
        this.governor = governor;
        this.leases = leases;
        this.leaseTtl = leaseTtl;
    }

    public void tick() {
        try {
            if (leases.tryAcquire("governor-refresh", leaseTtl).isPresent()) {
                refreshOnce();
            }
        } catch (RuntimeException e) {
            log.warn("governor refresh failed: {}", e.toString());
        }
    }

    /** One {@code GET /limits}; the usage it found, if the call was made and answered. */
    public Optional<ApiUsage> refreshOnce() {
        JsonNode body = rest.probe("/limits").body();
        JsonNode daily = body == null ? null : body.path("DailyApiRequests");
        if (daily == null || !daily.path("Max").canConvertToInt() || !daily.path("Remaining").canConvertToInt()) {
            return Optional.empty();
        }
        deliveriesUsedPercent = usedPercent(body.path("DailyDeliveredPlatformEvents"));
        int max = daily.path("Max").asInt();
        ApiUsage usage = new ApiUsage(max - daily.path("Remaining").asInt(), max);
        governor.observe(usage);
        return Optional.of(usage);
    }

    /** Gauge {@code syncbridge.sf.event.deliveries.used.percent} (docs/16 §3.1); NaN is not exported. */
    public double deliveriesUsedPercent() {
        return deliveriesUsedPercent;
    }

    /** {@code (Max - Remaining) / Max} in percent, or NaN when the org did not report the limit (OQ-08). */
    static double usedPercent(JsonNode limit) {
        if (!limit.path("Max").canConvertToInt() || !limit.path("Remaining").canConvertToInt()
                || limit.path("Max").asInt() <= 0) {
            return Double.NaN;
        }
        int max = limit.path("Max").asInt();
        return 100.0 * (max - limit.path("Remaining").asInt()) / max;
    }
}
