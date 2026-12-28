package dev.syncbridge.sync;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractOpsApiIT;
import dev.syncbridge.platform.api.AuditLog;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.sync.application.FieldPolicyService;
import dev.syncbridge.sync.domain.Strategy;
import dev.syncbridge.sync.port.FieldPolicyRepository;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * FR-12 AC2 / FR-39: a policy changed through the ops-api reaches another process within 60 s. The other process is
 * a second {@link FieldPolicyService} with its own cache over the same database and clock, built as each hub
 * process builds it.
 */
class FieldPolicyPropagationIT extends AbstractOpsApiIT {

    @Autowired
    FieldPolicyRepository repository;
    @Autowired
    AuditLog audit;
    @Autowired
    ClockPort clockPort;

    @Test // TS-019 (FR-12, FR-39): another process sees the change once its 30 s cache expires
    void policyChangeReachesAnotherProcessWithinSixtySeconds() {
        FieldPolicyService other = new FieldPolicyService(repository, audit, clockPort, FieldPolicyService.CACHE_TTL);
        assertThat(other.find("account", "shipping_address").orElseThrow().strategy())
                .isEqualTo(Strategy.LAST_WRITER_WINS);

        long v = jdbc.sql("SELECT version FROM sync.field_policy WHERE entity = 'account' AND field_group = "
                + "'shipping_address'").query(Long.class).single();
        assertThat(send("PUT", "/api/v1/field-policies/account/shipping_address", token("sb-admin"), """
                {"strategy":"SOURCE_OF_TRUTH","sourceOfTruth":"ERP","direction":"ERP_TO_SF","skewToleranceMs":2000,
                 "enabled":true,"reason":"ERP is the master for addresses from today","expectedVersion":%d}"""
                .formatted(v), actor(UUID.randomUUID().toString())).statusCode()).isEqualTo(200);

        assertThat(other.find("account", "shipping_address").orElseThrow().strategy())
                .as("still cached in the other process").isEqualTo(Strategy.LAST_WRITER_WINS);
        clock.advance(FieldPolicyService.CACHE_TTL.plus(Duration.ofSeconds(1)));
        assertThat(FieldPolicyService.CACHE_TTL).isLessThanOrEqualTo(Duration.ofSeconds(60));
        assertThat(other.find("account", "shipping_address").orElseThrow().strategy())
                .isEqualTo(Strategy.SOURCE_OF_TRUTH);
    }
}
