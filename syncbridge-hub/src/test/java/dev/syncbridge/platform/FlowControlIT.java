package dev.syncbridge.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.syncbridge.fixtures.AbstractHubIT;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.api.FlowState;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.platform.domain.OptimisticConflictException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** WF-13: pause/resume is version-checked and audited in the same transaction. */
class FlowControlIT extends AbstractHubIT {

    @Autowired FlowControl flows;
    @Autowired JdbcClient jdbc;

    @Test
    void pauseIsAuditedAndAStaleVersionIsRejected() {
        AuditActor operator = AuditActor.user("005J0000004AbCdIAK", "ops.user@example.invalid", "SB_OPERATOR");
        FlowState paused = flows.change(FlowId.SF_WRITE, false, "Salesforce maintenance window", operator, 0);
        assertThat(paused.running()).isFalse();
        assertThat(paused.version()).isEqualTo(1);
        assertThat(flows.isRunning(FlowId.SF_WRITE)).isFalse();

        assertThatThrownBy(() -> flows.change(FlowId.SF_WRITE, true, "resume with stale version", operator, 0))
                .isInstanceOf(OptimisticConflictException.class);

        assertThat(jdbc.sql("SELECT count(*) FROM platform.audit_event WHERE action = 'FLOW_PAUSED' AND target_id = 'sf-write' AND actor_role = 'SB_OPERATOR'")
                .query(Long.class).single()).isEqualTo(1L);
        flows.change(FlowId.SF_WRITE, true, "maintenance finished", operator, 1);
        assertThat(flows.isRunning(FlowId.SF_WRITE)).isTrue();
    }
}
