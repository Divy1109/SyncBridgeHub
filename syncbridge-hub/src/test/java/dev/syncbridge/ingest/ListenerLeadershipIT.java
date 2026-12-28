package dev.syncbridge.ingest;

import static dev.syncbridge.fixtures.FakePubSub.ACCOUNT_CHANNEL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.fixtures.AbstractListenerIT;
import dev.syncbridge.ingest.application.ListenerBatchService;
import dev.syncbridge.ingest.application.ListenerSettings;
import dev.syncbridge.ingest.application.ListenerSupervisor;
import dev.syncbridge.ingest.application.LostLeadershipException;
import dev.syncbridge.ingest.port.ChangeStreamPort;
import dev.syncbridge.ingest.port.CheckpointRepository;
import dev.syncbridge.ingest.port.ReplayId;
import dev.syncbridge.ingest.port.StartPosition;
import dev.syncbridge.ingest.port.StreamEvent;
import dev.syncbridge.platform.api.InstanceId;
import dev.syncbridge.platform.api.LeaseService;
import dev.syncbridge.platform.api.LoopHeartbeats;
import dev.syncbridge.platform.port.LeaseRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Constructor;
import java.time.Duration;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** FC-21: one active subscriber; takeover after the leader dies; the old leader's late write is fenced (RC-05). */
class ListenerLeadershipIT extends AbstractListenerIT {

    @Autowired
    ListenerBatchService batches;
    @Autowired
    CheckpointRepository checkpoints;
    @Autowired
    ChangeStreamPort streams;
    @Autowired
    LeaseRepository leaseRepository;
    @Autowired
    InstanceId leaderInstance;

    final ScheduledExecutorService standbyScheduler = Executors.newScheduledThreadPool(2);
    ListenerSupervisor standby;

    @AfterEach
    void stopStandby() {
        if (standby != null) {
            standby.shutdown();
        }
        standbyScheduler.shutdownNow();
    }

    @Test
    void singleActiveListenerAndFencedTakeover() throws Exception { // TS-121, FC-21
        InstanceId standbyId = new InstanceId("standby-host:1:test0001");
        standby = new ListenerSupervisor(leaseServiceFor(standbyId), streams, batches, checkpoints, standbyId,
                new ListenerSettings(List.of("/event/SB_Order_Submitted__e", ACCOUNT_CHANNEL,
                        "/data/OpportunityChangeEvent"), 100, Duration.ofSeconds(2), Duration.ofMillis(200),
                        StartPosition.Kind.EARLIEST, Duration.ofMillis(50), Duration.ofMillis(200),
                        List.of(Duration.ofMillis(20)), 10),
                standbyScheduler, new SimpleMeterRegistry(), new Random(7), d -> { }, LoopHeartbeats.NONE);

        listener.start();
        await().until(listener::isLeader);
        standby.start();
        await().until(() -> checkpointReplay(ACCOUNT_CHANNEL) == 2004);
        assertThat(standby.isLeader()).isFalse();
        assertThat(fake.openStreams()).isEqualTo(3);
        long oldEpoch = listener.epoch();

        listener.halt(); // the leader dies without releasing its lease

        await().atMost(Duration.ofSeconds(10)).until(standby::isLeader);
        assertThat(standby.epoch()).isEqualTo(oldEpoch + 1);
        await().until(() -> fake.openStreams() == 3);
        fake.keepAlive(ACCOUNT_CHANNEL); // no new events: the new leader writes its epoch on the keep-alive
        await().until(() -> jdbc.sql("SELECT leader_epoch FROM ingest.listener_checkpoint WHERE channel = :c")
                .param("c", ACCOUNT_CHANNEL).query(Long.class).single() == oldEpoch + 1);

        StreamEvent late = new StreamEvent(ACCOUNT_CHANNEL, "late-event", ReplayId.of(new byte[] {9}),
                "AccountChangeEvent-v1", """
                {"ChangeEventHeader":{"entityName":"Account","recordIds":["001J000000NwTrAIAQ"],"changeType":"UPDATE",
                 "commitTimestamp":1765540000000,"changedFields":["Name"]},"Name":"late"}""", null);
        assertThatThrownBy(() -> batches.storeBatch(ACCOUNT_CHANNEL, List.of(late), oldEpoch, leaderInstance.value()))
                .isInstanceOf(LostLeadershipException.class);
        assertThat(jdbc.sql("SELECT count(*) FROM messaging.inbox_event WHERE event_id = 'late-event'")
                .query(Long.class).single()).isZero();
        assertThat(checkpointReplay(ACCOUNT_CHANNEL)).isEqualTo(2004);
    }

    private LeaseService leaseServiceFor(InstanceId id) throws Exception {
        Class<?> impl = Class.forName("dev.syncbridge.platform.application.DefaultLeaseService");
        Constructor<?> c = impl.getDeclaredConstructor(LeaseRepository.class, InstanceId.class);
        c.setAccessible(true);
        return (LeaseService) c.newInstance(leaseRepository, id);
    }
}
