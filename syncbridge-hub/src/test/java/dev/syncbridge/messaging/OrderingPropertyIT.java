package dev.syncbridge.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractOutboxIT;
import dev.syncbridge.messaging.application.OutboxRelay;
import dev.syncbridge.messaging.port.QueuePublisher;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sqs.model.Message;

/**
 * FC-22 relay half: two relays with random send delays publish random interleavings of 5 groups; for every seed each
 * group reaches the queue in outbox order. The consumer half (three workers, slow ERP) is {@code ErpOrderingPropertyIT}.
 */
class OrderingPropertyIT extends AbstractOutboxIT {

    @Test
    void perGroupOrderSurvivesConcurrency() throws Exception { // TS-122, FC-22, NFR-03
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            for (long seed = 1; seed <= 100; seed++) { // each seed publishes and drains exactly its own messages
                runSeed(seed, pool);
            }
        }
    }

    private void runSeed(long seed, ExecutorService pool) throws Exception {
        Random random = new Random(seed);
        Map<String, List<Integer>> appended = new LinkedHashMap<>();
        int total = 10 + random.nextInt(21);
        for (int i = 0; i < total; i++) {
            String group = "order:006J00000000G" + random.nextInt(5) + "AAA";
            appended.computeIfAbsent(group, g -> new ArrayList<>()).add(i);
            append(group, "Cmd", i);
        }
        // jitter, not waiting: perturbs the interleaving of the two relays
        QueuePublisher jittery = (destination, batch) -> {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(random.nextInt(4)));
            return publisher.send(destination, batch);
        };
        List<CompletableFuture<Void>> relays = new ArrayList<>();
        for (int r = 0; r < 2; r++) {
            OutboxRelay relay = relay("relay-" + r, Duration.ofSeconds(30), jittery);
            relays.add(CompletableFuture.runAsync(() -> {
                while (unpublished() > 0) {
                    relay.pollOnce();
                }
            }, pool));
        }
        CompletableFuture.allOf(relays.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);

        Map<String, List<Integer>> delivered = new LinkedHashMap<>();
        for (Message m : receiveCommands(total)) {
            int seq = Integer.parseInt(m.body().replaceAll("(?s).*\"seq\":\\s*(\\d+).*", "$1"));
            delivered.computeIfAbsent(group(m), g -> new ArrayList<>()).add(seq);
        }
        assertThat(delivered).as("seed %d", seed).isEqualTo(appended);
        assertThat(unpublished()).isZero();
    }
}
