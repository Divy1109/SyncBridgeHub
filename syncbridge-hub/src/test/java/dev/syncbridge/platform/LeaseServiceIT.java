package dev.syncbridge.platform;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractHubIT;
import dev.syncbridge.platform.api.LeaseGrant;
import dev.syncbridge.platform.api.LeaseService;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** WF-15 lease rules; the database part of TS-121 (single holder, takeover after expiry, epoch increases). */
class LeaseServiceIT extends AbstractHubIT {

    @Autowired LeaseService leases;
    @Autowired JdbcClient jdbc;

    @Test
    void secondInstanceIsStandbyUntilTheLeaseExpiresThenTakesOverWithAHigherEpoch() {
        Optional<LeaseGrant> first = leases.tryAcquire("listener", Duration.ofSeconds(30));
        assertThat(first).isPresent();
        assertThat(first.get().epoch()).isEqualTo(1);

        // Renewal by the holder keeps the epoch.
        assertThat(leases.tryAcquire("listener", Duration.ofSeconds(30))).get().extracting(LeaseGrant::epoch).isEqualTo(1L);

        // Another instance (simulated by another holder name) cannot take a live lease.
        String other = "other-host:1:abcd1234";
        assertThat(acquireAs(other)).isZero();

        // Expire the lease in the database clock's terms, then the other instance takes over.
        jdbc.sql("UPDATE platform.leader_lease SET expires_at = now() - interval '1 second' WHERE lease_name = 'listener'").update();
        assertThat(acquireAs(other)).isEqualTo(1);
        assertThat(leases.current("listener")).get().satisfies(g -> {
            assertThat(g.holder()).isEqualTo(other);
            assertThat(g.epoch()).isEqualTo(2);
        });
        // The old holder is now standby.
        assertThat(leases.tryAcquire("listener", Duration.ofSeconds(30))).isEmpty();
    }

    @Test
    void releaseFreesTheLeaseImmediately() {
        assertThat(leases.tryAcquire("reconciler", Duration.ofSeconds(30))).isPresent();
        assertThat(leases.release("reconciler")).isTrue();
        assertThat(acquireAs("other-host:2:ffff0000")).isEqualTo(1);
    }

    private int acquireAs(String holder) {
        return jdbc.sql("""
                INSERT INTO platform.leader_lease AS l (lease_name, holder, expires_at)
                VALUES ((SELECT lease_name FROM platform.leader_lease LIMIT 1), :h, now() + interval '30 seconds')
                ON CONFLICT (lease_name) DO UPDATE SET holder = EXCLUDED.holder, epoch = l.epoch + 1,
                       expires_at = EXCLUDED.expires_at
                 WHERE l.expires_at < now() OR l.holder = EXCLUDED.holder""").param("h", holder).update();
    }
}
