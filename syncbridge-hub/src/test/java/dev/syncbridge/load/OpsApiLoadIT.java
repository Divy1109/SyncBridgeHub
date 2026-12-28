package dev.syncbridge.load;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractOpsApiIT;
import dev.syncbridge.fixtures.OpsTokens;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * NT-04 (docs/17 §6): 20 virtual users against the ops-api of one hub (in this JVM, Tomcat on a random port), 80 %
 * reads and 20 % mutations (API-07 resync, each on its own seeded record). Every user is an operator with its own
 * actor ID, so each has its own rate-limit buckets (docs/11 §2.5: 60 reads and 20 mutations a minute); one request
 * every 1.5 s stays inside them. The test clock follows real time, so buckets refill and tokens stay fresh. Local
 * numbers only.
 */
@Tag("load")
class OpsApiLoadIT extends AbstractOpsApiIT {

    private static final int USERS = 20;
    private static final Duration DURATION = Duration.ofMinutes(Long.getLong("nt04.minutes", 10));
    private static final Duration PACE = Duration.ofMillis(1_500);
    private static final long SEED = Long.getLong("nt04.seed", 20261215L);
    private static final int RECORDS = 3_000;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test // NT-04: p95 <= 500 ms reads, <= 1 s mutations, < 1 % errors
    void twentyOperatorsStayWithinTheLatencyAndErrorTargets() throws Exception {
        System.out.println("NT-04 seed " + SEED);
        List<UUID> records = seedRecords();
        ConcurrentLinkedQueue<UUID> unused = new ConcurrentLinkedQueue<>(records);
        List<Double> reads = Collections.synchronizedList(new ArrayList<>());
        List<Double> mutations = Collections.synchronizedList(new ArrayList<>());
        Map<String, AtomicLong> statuses = new ConcurrentHashMap<>();
        AtomicInteger readErrors = new AtomicInteger();
        AtomicInteger mutationErrors = new AtomicInteger();

        Instant base = clock.instant();
        long started = System.nanoTime();
        ScheduledExecutorService pool = Executors.newScheduledThreadPool(USERS + 1);
        pool.scheduleAtFixedRate(() -> clock.set(base.plusNanos(System.nanoTime() - started)), 0, 100,
                TimeUnit.MILLISECONDS);
        for (int u = 0; u < USERS; u++) {
            String actor = "005J0000000Ld%03dAA".formatted(u);
            Random random = new Random(SEED + u);
            pool.scheduleAtFixedRate(() -> {
                boolean mutate = random.nextInt(100) < 20;
                UUID record = records.get(random.nextInt(records.size()));
                try {
                    HttpRequest req;
                    if (mutate) {
                        UUID target = unused.poll();
                        req = request("/api/v1/sync-records/" + target + "/resync", actor)
                                .header("Idempotency-Key", UUID.randomUUID().toString())
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(
                                        "{\"direction\":\"SF_TO_ERP\",\"reason\":\"NT-04 load test\"}")).build();
                    } else {
                        req = request(readPath(random.nextInt(8), record), actor).GET().build();
                    }
                    long t0 = System.nanoTime();
                    HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
                    double ms = (System.nanoTime() - t0) / 1e6;
                    statuses.computeIfAbsent((mutate ? "mutation " : "read ") + r.statusCode(),
                            k -> new AtomicLong()).incrementAndGet();
                    (mutate ? mutations : reads).add(ms);
                    if (r.statusCode() != (mutate ? 202 : 200)) {
                        (mutate ? mutationErrors : readErrors).incrementAndGet();
                    }
                } catch (Exception e) {
                    statuses.computeIfAbsent("exception " + e.getClass().getSimpleName(), k -> new AtomicLong())
                            .incrementAndGet();
                    (mutate ? mutationErrors : readErrors).incrementAndGet();
                }
            }, u * PACE.toMillis() / USERS, PACE.toMillis(), TimeUnit.MILLISECONDS);
        }
        pool.schedule(pool::shutdown, DURATION.toMillis(), TimeUnit.MILLISECONDS);
        assertThat(pool.awaitTermination(DURATION.plusMinutes(2).toMillis(), TimeUnit.MILLISECONDS)).isTrue();
        double seconds = (System.nanoTime() - started) / 1e9;

        int total = reads.size() + mutations.size();
        double errorRate = 100.0 * (readErrors.get() + mutationErrors.get()) / Math.max(1, total);
        LoadReport r = new LoadReport("NT-04", USERS + " operators, one request every " + PACE.toMillis()
                + " ms each for " + DURATION.toMinutes() + " min, 80 % reads (8 GET endpoints) / 20 % API-07 "
                + "resync; ops-api in the test JVM; seed " + SEED)
                .put("requests", total).put("wallSeconds", LoadReport.round(seconds))
                .put("requestsPerSecond", LoadReport.round(total / seconds))
                .put("statuses", new java.util.TreeMap<>(statuses))
                .put("readErrors", readErrors.get()).put("mutationErrors", mutationErrors.get())
                .put("errorPercent", LoadReport.round(errorRate))
                .distribution("readMillis", new ArrayList<>(reads))
                .distribution("mutationMillis", new ArrayList<>(mutations));
        r.write();
        assertThat(r.p95("readMillis")).as("reads p95").isLessThanOrEqualTo(500.0);
        assertThat(r.p95("mutationMillis")).as("mutations p95").isLessThanOrEqualTo(1_000.0);
        assertThat(errorRate).as("error percent").isLessThan(1.0);
    }

    private HttpRequest.Builder request(String path, String actor) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + OpsTokens.token("sb-operator", clock.instant()))
                .header("X-SB-Actor-Id", actor).header("X-SB-Actor-Name", "load-" + actor + "@syncbridge.example")
                .timeout(Duration.ofSeconds(10));
    }

    private static String readPath(int pick, UUID record) {
        return switch (pick) {
            case 0 -> "/api/v1/status";
            case 1 -> "/api/v1/sync-records/" + record;
            case 2 -> "/api/v1/sync-records/" + record + "/timeline";
            case 3 -> "/api/v1/inbox-events";
            case 4 -> "/api/v1/sagas";
            case 5 -> "/api/v1/flows";
            case 6 -> "/api/v1/dlq-messages";
            default -> "/api/v1/listener/channels";
        };
    }

    /** Account sync records, one resync each; enough for 20 % of every request with room to spare. */
    private List<UUID> seedRecords() {
        List<UUID> ids = new ArrayList<>();
        for (int n = 0; n < RECORDS; n++) {
            UUID id = UUID.randomUUID();
            ids.add(id);
            jdbc.sql("""
                    INSERT INTO sync.sync_record (id, entity, sf_id, erp_id, status, group_state, version,
                           last_synced_at)
                    VALUES (:id, 'account', :sf, :erp, 'ACTIVE', '{}'::jsonb, 1, now())""")
                    .param("id", id).param("sf", "001J0003L%07dAQ".formatted(n)).param("erp", "C-%06d".formatted(n))
                    .update();
        }
        return ids;
    }
}
