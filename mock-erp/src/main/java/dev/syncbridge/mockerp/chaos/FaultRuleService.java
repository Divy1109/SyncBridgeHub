package dev.syncbridge.mockerp.chaos;

import dev.syncbridge.mockerp.domain.FaultRule;
import dev.syncbridge.mockerp.domain.FaultType;
import dev.syncbridge.mockerp.persistence.FaultRuleRepository;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.AntPathMatcher;

/**
 * Chaos rules (FR-41, ERP-10): picks the first active rule that matches a request and whose dice roll fires. A rule with
 * a {@code seed} rolls from its own {@link Random}, so the same sequence of requests sees the same faults.
 */
@Service
public class FaultRuleService {

    static final String API_PREFIX = "/erp/v1";
    private final FaultRuleRepository rules;
    private final AntPathMatcher matcher = new AntPathMatcher();
    private final Map<UUID, Random> seeded = new ConcurrentHashMap<>();

    public FaultRuleService(FaultRuleRepository rules) {
        this.rules = rules;
    }

    @Transactional
    public FaultRule add(String pattern, String method, FaultType type, double probability, int delayMs,
                         @Nullable Integer remainingCount, @Nullable Long ttlSeconds, @Nullable Long seed) {
        return rules.insert(pattern, method.toUpperCase(java.util.Locale.ROOT), type, probability, delayMs,
                remainingCount, ttlSeconds, seed);
    }

    @Transactional(readOnly = true)
    public List<FaultRule> all() {
        return rules.all();
    }

    @Transactional
    public void remove(UUID id) {
        rules.delete(id);
        seeded.remove(id);
    }

    @Transactional
    public void clear() {
        rules.deleteAll();
        seeded.clear();
    }

    /** The HTTP fault to apply to this request, consuming one use of its rule. */
    @Transactional
    public Optional<FaultRule> pick(String method, String path) {
        String relative = path.startsWith(API_PREFIX) ? path.substring(API_PREFIX.length()) : path;
        for (FaultRule rule : rules.active()) {
            if (!rule.faultType().httpFault()) {
                continue;
            }
            boolean methodMatches = "*".equals(rule.httpMethod()) || rule.httpMethod().equalsIgnoreCase(method);
            boolean pathMatches = matcher.match(rule.endpointPattern(), relative)
                    || matcher.match(rule.endpointPattern(), path);
            if (methodMatches && pathMatches && roll(rule) && rules.consume(rule.id())) {
                return Optional.of(rule);
            }
        }
        return Optional.empty();
    }

    private boolean roll(FaultRule rule) {
        if (rule.probability() >= 1.0) {
            return true;
        }
        Long seed = rule.seed();
        Random random = seed == null ? ThreadLocalRandom.current()
                : seeded.computeIfAbsent(rule.id(), id -> new Random(seed));
        synchronized (random) {
            return random.nextDouble() < rule.probability();
        }
    }
}
