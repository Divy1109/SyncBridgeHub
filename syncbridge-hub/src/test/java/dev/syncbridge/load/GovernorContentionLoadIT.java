package dev.syncbridge.load;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.fixtures.AbstractWriterIT;
import dev.syncbridge.fixtures.ChildHubs;
import dev.syncbridge.fixtures.CompositeEcho;
import dev.syncbridge.fixtures.FakeErp;
import dev.syncbridge.fixtures.HubProcess;
import dev.syncbridge.fixtures.TestDatabase;
import dev.syncbridge.sfwriter.api.SfWriteRequest;
import dev.syncbridge.sfwriter.api.WriteOrigin;
import dev.syncbridge.sfwriter.port.WriteLane;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * NT-05 (docs/17 §6): three writer processes (the production jar, writer role only, one record per call) drain 1,500
 * Salesforce writes against a LIVE lane holding exactly 1,000 tokens and no refill. Every call takes its token from
 * the same {@code salesforce.api_budget} row (ADR-0011), which is where writers would contend. Lock waits are sampled
 * from {@code pg_stat_activity} every 10 ms. Local numbers only.
 */
@Tag("load")
class GovernorContentionLoadIT extends AbstractWriterIT {

    private static final int BUDGET = 1_000;
    private static final int WRITES = 1_500;
    private static final int WRITERS = 3;

    @Test // NT-05: never exceeds the budget; lock wait < 5 %
    void threeWritersNeverSpendMoreThanTheBudget() throws Exception {
        sf.stubFor(patch(urlEqualTo(COMPOSITE)).willReturn(aResponse().withTransformers(CompositeEcho.NAME)));
        jdbc.sql("""
                UPDATE salesforce.api_budget SET tokens = :b, capacity = :b, refill_per_second = 0
                 WHERE lane = 'LIVE'""").param("b", BUDGET).update();
        jdbc.sql("UPDATE salesforce.api_budget SET tokens = 0, refill_per_second = 0 WHERE lane IN ('REPAIR', "
                + "'BACKFILL')").update();
        tx.executeWithoutResult(s -> {
            for (int n = 0; n < WRITES; n++) {
                queue.enqueue(new SfWriteRequest("Opportunity", "006J0005L%07dAV".formatted(n),
                        Map.of("SB_Sync_Status__c", "SYNCED"), WriteLane.LIVE,
                        new WriteOrigin(WriteOrigin.Kind.OPERATOR, "nt05-" + n, false), CORRELATION));
            }
        });

        AtomicLong active = new AtomicLong();
        AtomicLong lockWaiting = new AtomicLong();
        AtomicLong budgetRowWaits = new AtomicLong();
        ScheduledExecutorService sampler = Executors.newSingleThreadScheduledExecutor();
        List<HubProcess> hubs = new ArrayList<>();
        long start = System.nanoTime();
        try {
            for (int i = 0; i < WRITERS; i++) {
                hubs.add(ChildHubs.start("nt05-w" + i, TestDatabase.jdbcUrl(), FakeErp.shared(), sf,
                        "--spring.profiles.active=writer", "--syncbridge.writer.batch-max=1"));
            }
            sampler.scheduleAtFixedRate(() -> sample(active, lockWaiting, budgetRowWaits), 0, 10,
                    TimeUnit.MILLISECONDS);
            await("the budget is spent").atMost(Duration.ofMinutes(5)).pollInterval(Duration.ofMillis(500))
                    .until(() -> calls() >= BUDGET);
            await("no call beyond the budget").during(Duration.ofSeconds(10)).atMost(Duration.ofSeconds(15))
                    .until(() -> calls() == BUDGET);
        } catch (RuntimeException e) {
            throw new AssertionError("calls " + calls() + "\n" + hubs.stream().map(HubProcess::tail)
                    .reduce("", (a, b) -> a + "\n--- hub ---\n" + b), e);
        } finally {
            sampler.shutdownNow();
            sampler.awaitTermination(5, TimeUnit.SECONDS);
            hubs.forEach(HubProcess::close);
        }
        double seconds = (System.nanoTime() - start) / 1e9;

        Map<String, Object> rows = jdbc.sql("""
                SELECT count(*) FILTER (WHERE status = 'SUCCEEDED') AS succeeded,
                       count(*) FILTER (WHERE status = 'PENDING') AS pending,
                       count(*) FILTER (WHERE status NOT IN ('SUCCEEDED', 'PENDING')) AS other
                  FROM sfwriter.sf_write_request""").query().singleRow();
        double tokensLeft = jdbc.sql("SELECT tokens::float8 FROM salesforce.api_budget WHERE lane = 'LIVE'")
                .query(Double.class).single();
        double lockPercent = 100.0 * lockWaiting.get() / Math.max(1, active.get());
        LoadReport r = new LoadReport("NT-05", WRITERS + " writer processes, " + WRITES + " writes of one record "
                + "each, LIVE lane " + BUDGET + " tokens and no refill")
                .put("salesforceCalls", calls()).put("budget", BUDGET).put("tokensLeft", tokensLeft)
                .put("writeRows", rows).put("wallSeconds", LoadReport.round(seconds))
                .put("activeBackendSamples", active.get()).put("lockWaitSamples", lockWaiting.get())
                .put("lockWaitSamplesOnBudget", budgetRowWaits.get())
                .put("lockWaitPercent", LoadReport.round(lockPercent));
        r.write();
        assertThat(calls()).as("calls never exceed the budget").isEqualTo(BUDGET);
        assertThat(tokensLeft).isGreaterThanOrEqualTo(0.0).isLessThan(1.0);
        assertThat(lockPercent).as("lock wait percent of active app backends").isLessThan(5.0);
    }

    private int calls() {
        return sf.findAll(patchRequestedFor(urlEqualTo(COMPOSITE))).size();
    }

    /** One look at the app role's active backends: how many wait on a lock, and of those how many on the budget. */
    private void sample(AtomicLong active, AtomicLong lockWaiting, AtomicLong budgetRowWaits) {
        try {
            Map<String, Object> s = jdbc.sql("""
                    SELECT count(*) AS active,
                           count(*) FILTER (WHERE wait_event_type = 'Lock') AS waiting,
                           count(*) FILTER (WHERE wait_event_type = 'Lock' AND query LIKE '%api_budget%') AS budget
                      FROM pg_stat_activity
                     WHERE usename = :u AND state = 'active' AND pid <> pg_backend_pid()""")
                    .param("u", TestDatabase.APP).query().singleRow();
            active.addAndGet(((Number) s.get("active")).longValue());
            lockWaiting.addAndGet(((Number) s.get("waiting")).longValue());
            budgetRowWaits.addAndGet(((Number) s.get("budget")).longValue());
        } catch (RuntimeException e) {
            // a sample lost while the pool is busy does not change the ratio's meaning
        }
    }
}
