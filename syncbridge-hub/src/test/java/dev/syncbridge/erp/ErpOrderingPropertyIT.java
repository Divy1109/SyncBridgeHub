package dev.syncbridge.erp;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import dev.syncbridge.fixtures.AbstractErpIT;
import dev.syncbridge.messaging.api.OutboxMessage;
import dev.syncbridge.messaging.application.OutboxRelay;
import dev.syncbridge.messaging.port.QueuePublisher;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;

/**
 * FC-22 end to end: two relays with random send jitter and three consumer workers with a randomly slow ERP. For every
 * seed, each group's commands reach the ERP in outbox order (the relay half alone is {@code OrderingPropertyIT}).
 */
class ErpOrderingPropertyIT extends AbstractErpIT {

    static final UUID CORRELATION = UUID.fromString("0193b7e2-5a10-7c3e-9d41-6f2a8b1c0e01");

    @Test
    void perGroupOrderSurvivesConcurrency() throws Exception { // TS-122, FC-22, NFR-03 (consumer half)
        erp.stubFor(post(urlMatching("/erp/v1/orders/.*/cancellation")).willReturn(aResponse().withStatus(200)
                .withBody("{\"status\":\"CANCELLED\"}").withUniformRandomDelay(0, 6)));
        ScheduledExecutorService consumers = Executors.newScheduledThreadPool(3, Thread.ofVirtual().factory());
        poller.start(consumers);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            for (long seed = 1; seed <= 100; seed++) {
                runSeed(seed, pool);
            }
        } finally {
            poller.stop();
            consumers.shutdownNow();
        }
    }

    private void runSeed(long seed, ExecutorService pool) throws Exception {
        erp.resetRequests();
        Random random = new Random(seed);
        Map<String, List<Integer>> appended = new LinkedHashMap<>();
        int total = 10 + random.nextInt(21);
        for (int i = 0; i < total; i++) {
            String order = "SO-S" + seed + "G" + random.nextInt(5);
            appended.computeIfAbsent(order, g -> new ArrayList<>()).add(i);
            int seq = i;
            tx.executeWithoutResult(s -> appender.append(OutboxMessage.command("CancelSalesOrder", "order:" + order,
                    "order", order, "{\"erpOrderId\":\"" + order + "\",\"reason\":\"seq=" + seq + "\"}", CORRELATION,
                    "test:" + order + ":" + seq)));
        }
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
        await().atMost(Duration.ofSeconds(30)).until(() -> erp.getAllServeEvents().size() >= total);

        Map<String, List<Integer>> reached = new LinkedHashMap<>();
        for (ServeEvent e : erp.getAllServeEvents().reversed()) { // journal is newest first
            String order = e.getRequest().getUrl().replaceAll(".*/orders/([^/]+)/cancellation", "$1");
            int seq = Integer.parseInt(e.getRequest().getBodyAsString().replaceAll("(?s).*seq=(\\d+).*", "$1"));
            reached.computeIfAbsent(order, g -> new ArrayList<>()).add(seq);
        }
        assertThat(reached).as("seed %d", seed).isEqualTo(appended);
    }
}
