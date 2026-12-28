package dev.syncbridge.sync.application;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.AuditEntry;
import dev.syncbridge.platform.api.AuditLog;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.CorrelationContext;
import dev.syncbridge.platform.domain.OptimisticConflictException;
import dev.syncbridge.sync.domain.Direction;
import dev.syncbridge.sync.domain.FieldPolicy;
import dev.syncbridge.sync.domain.Side;
import dev.syncbridge.sync.domain.Strategy;
import dev.syncbridge.sync.port.FieldPolicyRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.transaction.annotation.Transactional;

/**
 * ENT-06 field policies for the resolver (FR-12, FR-39, ADR-0012). Policies are data: they are cached for 30 s, so a
 * change made on any instance takes effect everywhere within that time (FR-12 AC2 asks for at most 60 s). The cache
 * expires on the {@link ClockPort}; a miss reloads in the caller's thread and transaction, never inside a cache
 * compute (docs/18 §5).
 */
public class FieldPolicyService {

    public static final Duration CACHE_TTL = Duration.ofSeconds(30);
    private static final String ALL = "all";
    private final FieldPolicyRepository policies;
    private final AuditLog audit;
    private final Cache<String, Map<String, FieldPolicy>> cache;

    public FieldPolicyService(FieldPolicyRepository policies, AuditLog audit, ClockPort clock, Duration ttl) {
        this.policies = policies;
        this.audit = audit;
        this.cache = Caffeine.newBuilder().expireAfterWrite(ttl).maximumSize(1).ticker(() -> nanos(clock.now()))
                .build();
    }

    /** The policy the resolver applies to {@code entity.group}; empty when the group has none (not synchronised). */
    public Optional<FieldPolicy> find(String entity, String group) {
        Map<String, FieldPolicy> all = cache.getIfPresent(ALL);
        if (all == null) {
            all = load();
            cache.put(ALL, all);
        }
        return Optional.ofNullable(all.get(key(entity, group)));
    }

    /** Current rows from the database, uncached (API-24). */
    @Transactional(readOnly = true)
    public List<FieldPolicy> all() {
        return policies.findAll();
    }

    /** API-25: version-checked change of strategy, owner, direction, tolerance or switch; audited (FR-36, FR-39). */
    @Transactional
    public FieldPolicy change(String entity, String group, Strategy strategy, @Nullable Side sourceOfTruth,
                              Direction direction, Duration skewTolerance, boolean enabled, String reason,
                              AuditActor actor, long expectedVersion) {
        if (reason.isBlank() || reason.length() < 10 || reason.length() > 500) {
            throw new IllegalArgumentException("A policy change needs a reason of 10–500 characters");
        }
        FieldPolicy before = policies.findAll().stream()
                .filter(p -> p.entity().equals(entity) && p.fieldGroup().equals(group)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No field policy " + entity + "." + group));
        FieldPolicy wanted = new FieldPolicy(entity, group, before.fields(), strategy,
                strategy == Strategy.SOURCE_OF_TRUTH ? sourceOfTruth : null, direction, skewTolerance, enabled,
                before.version());
        FieldPolicy after = policies.update(wanted, expectedVersion, actor.id() == null ? actor.type() : actor.id())
                .orElseThrow(() -> new OptimisticConflictException("field_policy " + entity + "." + group));
        audit.append(new AuditEntry(actor, "POLICY_CHANGED", "field_policy", entity + "." + group, reason,
                describe(before), describe(after), "SUCCEEDED", null, CorrelationContext.current().orElse(null)));
        cache.invalidateAll();
        return after;
    }

    private Map<String, FieldPolicy> load() {
        Map<String, FieldPolicy> m = new LinkedHashMap<>();
        for (FieldPolicy p : policies.findAll()) {
            m.put(key(p.entity(), p.fieldGroup()), p);
        }
        return Map.copyOf(m);
    }

    private static String describe(FieldPolicy p) {
        return "{\"strategy\":\"" + p.strategy() + "\",\"sourceOfTruth\":"
                + (p.sourceOfTruth() == null ? "null" : "\"" + p.sourceOfTruth() + "\"") + ",\"direction\":\""
                + p.direction() + "\",\"skewToleranceMs\":" + p.skewTolerance().toMillis() + ",\"enabled\":"
                + p.enabled() + ",\"version\":" + p.version() + "}";
    }

    private static String key(String entity, String group) {
        return entity + "." + group;
    }

    private static long nanos(Instant i) {
        return i.getEpochSecond() * 1_000_000_000L + i.getNano();
    }
}
