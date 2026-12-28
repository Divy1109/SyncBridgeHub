package dev.syncbridge.platform.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.platform.api.FlowState;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.platform.port.FlowControlRepository;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class FlowControlServiceTest {

    // TS-114 (FC-14): while the flow-state load waits on the database, the loops asking for the same flow must not
    // pin every carrier thread; the load's progress needs another virtual thread (Hikari's connection hand-off)
    @Test
    void slowFlowStateLoadLeavesCarriersFreeForOtherVirtualThreads() throws InterruptedException {
        CountDownLatch inLoad = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FlowControlService service = new FlowControlService(new BlockingRepository(inLoad, release), entry -> { });
        int callers = Runtime.getRuntime().availableProcessors() * 4;
        AtomicInteger answered = new AtomicInteger();

        Thread.ofVirtual().start(() -> {
            service.isRunning(FlowId.ERP_DISPATCH);
            answered.incrementAndGet();
        });
        assertThat(inLoad.await(5, TimeUnit.SECONDS)).as("load started").isTrue();
        List<Thread> waiting = new ArrayList<>();
        for (int i = 0; i < callers; i++) {
            waiting.add(Thread.ofVirtual().start(() -> {
                service.isRunning(FlowId.ERP_DISPATCH);
                answered.incrementAndGet();
            }));
        }
        await().atMost(Duration.ofSeconds(5)).until(() -> waiting.stream()
                .filter(t -> t.getState() == Thread.State.BLOCKED || t.getState() == Thread.State.WAITING).count()
                >= Runtime.getRuntime().availableProcessors() - 1); // the loading thread holds one carrier

        Thread.ofVirtual().start(release::countDown); // like the hand-off, it needs a free carrier to run

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(answered).hasValue(callers + 1));
    }

    private record BlockingRepository(CountDownLatch inLoad, CountDownLatch release) implements FlowControlRepository {

        @Override
        public List<FlowState> findAll() {
            return List.of();
        }

        @Override
        public Optional<FlowState> find(FlowId flow) {
            inLoad.countDown();
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return Optional.empty();
        }

        @Override
        public Optional<FlowState> update(FlowId flow, boolean running, @Nullable String reason, String changedBy,
                                          long expectedVersion) {
            return Optional.empty();
        }
    }
}
