package dev.syncbridge.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.syncbridge.fixtures.AbstractHubIT;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.AuditLog;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.domain.OptimisticConflictException;
import dev.syncbridge.sync.application.FieldPolicyService;
import dev.syncbridge.sync.domain.Direction;
import dev.syncbridge.sync.domain.FieldPolicy;
import dev.syncbridge.sync.domain.Strategy;
import dev.syncbridge.sync.port.FieldPolicyRepository;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

class FieldPolicyIT extends AbstractHubIT {

    static final AuditActor ADMIN = AuditActor.user("005J0000009AdmAAA", "Synthetic Admin", "SB_ADMIN");

    @Autowired
    FieldPolicyService policies;
    @Autowired
    FieldPolicyRepository repository;
    @Autowired
    AuditLog audit;
    @Autowired
    ClockPort clockPort;
    @Autowired
    JdbcClient jdbc;

    // FR-12 AC2: a policy changed on one instance takes effect on another within 60 s (cache 30 s), no redeploy
    @Test
    void policyChangeReachesAnotherInstanceWithinTheCacheTime() {
        FieldPolicyService otherInstance = new FieldPolicyService(repository, audit, clockPort,
                FieldPolicyService.CACHE_TTL);
        assertThat(otherInstance.find("account", "shipping_address")).get()
                .extracting(FieldPolicy::strategy).isEqualTo(Strategy.LAST_WRITER_WINS);

        FieldPolicy changed = policies.change("account", "shipping_address", Strategy.MANUAL_REVIEW, null,
                Direction.BIDIRECTIONAL, Duration.ofMillis(2000), true, "Business owner wants every address reviewed",
                ADMIN, 0);

        assertThat(changed.version()).isEqualTo(1);
        assertThat(policies.find("account", "shipping_address")).get().extracting(FieldPolicy::strategy)
                .as("the changing instance sees it at once").isEqualTo(Strategy.MANUAL_REVIEW);
        assertThat(otherInstance.find("account", "shipping_address")).get().extracting(FieldPolicy::strategy)
                .as("still cached elsewhere").isEqualTo(Strategy.LAST_WRITER_WINS);
        clock.advance(FieldPolicyService.CACHE_TTL.plusMillis(1));
        assertThat(otherInstance.find("account", "shipping_address")).get().extracting(FieldPolicy::strategy)
                .isEqualTo(Strategy.MANUAL_REVIEW);
        assertThat(jdbc.sql("SELECT count(*) FROM platform.audit_event WHERE action = 'POLICY_CHANGED'"
                        + " AND target_id = 'account.shipping_address' AND actor_role = 'SB_ADMIN'"
                        + " AND before ->> 'strategy' = 'LAST_WRITER_WINS' AND after ->> 'strategy' = 'MANUAL_REVIEW'")
                .query(Long.class).single()).isEqualTo(1);
    }

    // RC-08 style: a change against a stale version is refused and leaves no audit trail of a change
    @Test
    void aStaleVersionIsRefused() {
        assertThatThrownBy(() -> policies.change("account", "shipping_address", Strategy.MANUAL_REVIEW, null,
                Direction.BIDIRECTIONAL, Duration.ofMillis(2000), true, "Stale form submitted by an admin", ADMIN, 7))
                .isInstanceOf(OptimisticConflictException.class);

        assertThat(repository.findAll()).filteredOn(p -> p.fieldGroup().equals("shipping_address"))
                .singleElement().extracting(FieldPolicy::version).isEqualTo(0L);
        assertThat(jdbc.sql("SELECT count(*) FROM platform.audit_event WHERE action = 'POLICY_CHANGED'")
                .query(Long.class).single()).isZero();
    }

    // ENT-06 ck_policy_source: SOURCE_OF_TRUTH needs an owner; the tolerance stays within 0–60 s
    @Test
    void invalidPoliciesAreRefusedBeforeTheDatabase() {
        assertThatThrownBy(() -> policies.change("account", "shipping_address", Strategy.SOURCE_OF_TRUTH, null,
                Direction.BIDIRECTIONAL, Duration.ofMillis(2000), true, "Owner forgotten on purpose", ADMIN, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> policies.change("account", "shipping_address", Strategy.LAST_WRITER_WINS, null,
                Direction.BIDIRECTIONAL, Duration.ofSeconds(61), true, "Tolerance far too large", ADMIN, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> policies.change("account", "shipping_address", Strategy.MANUAL_REVIEW, null,
                Direction.BIDIRECTIONAL, Duration.ofMillis(2000), true, "short", ADMIN, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
