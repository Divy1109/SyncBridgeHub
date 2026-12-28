package dev.syncbridge.load;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import dev.syncbridge.fixtures.AbstractErpFailureIT;
import dev.syncbridge.fixtures.ChildHubs;
import dev.syncbridge.fixtures.HubProcess;
import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.fixtures.TestDatabase;
import dev.syncbridge.fixtures.TestQueues;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * NT-02 and NT-03 (docs/17 §6) against one hub process in the consumer, writer and relay roles (real loops, the
 * production jar), the in-JVM fake ERP (healthy) and Salesforce in WireMock. Local numbers only: one laptop, every
 * component on it, no network latency to Salesforce or AWS.
 */
@Tag("load")
class OrderPathLoadIT extends AbstractErpFailureIT {

    private static final int ORDERS = 200;
    private static final Duration ORDER_INTERVAL = Duration.ofMillis(1_500); // 200 orders in 5 minutes
    private static final String[] STATUSES = {"PICKING", "SHIPPED", "DELIVERED"};
    private final JsonMapper json = JsonMapper.builder().build();

    @Test // NT-02 (NFR-06 p95 <= 30 s) then NT-03 (NFR-07 p95 <= 60 s)
    void ordersAndStatusEventsMeetTheirLatencyTargets() throws Exception {
        try (HubProcess hub = ChildHubs.start("nt02", TestDatabase.jdbcUrl(), fakeErp, sf)) {
            orderBurst(hub);
            statusFreshness(hub);
        }
    }

    private void orderBurst(HubProcess hub) throws InterruptedException {
        AtomicInteger stored = new AtomicInteger();
        long start = System.nanoTime();
        ScheduledExecutorService pace = Executors.newSingleThreadScheduledExecutor();
        try {
            pace.scheduleAtFixedRate(() -> {
                int n = stored.incrementAndGet();
                if (n <= ORDERS) {
                    storeOrderEvent("nt02-" + n, opportunity(n), Northwind.WORKED_SNAPSHOT_JSON);
                }
            }, 0, ORDER_INTERVAL.toMillis(), TimeUnit.MILLISECONDS);
            awaitOrFail(hub, "200 sagas COMPLETED", Duration.ofMinutes(15), () -> sagas("COMPLETED") == ORDERS);
        } finally {
            pace.shutdownNow();
            pace.awaitTermination(5, TimeUnit.SECONDS);
        }
        double seconds = (System.nanoTime() - start) / 1e9;

        List<Double> toCreated = jdbc.sql("""
                SELECT extract(epoch FROM l.completed_at - i.received_at)::float8
                  FROM saga.saga_instance s JOIN messaging.inbox_event i ON i.id = s.source_inbox_event_id
                  JOIN saga.saga_step_log l ON l.saga_id = s.id AND l.step = 'CREATE_ORDER' AND l.status = 'SUCCEEDED'
                 WHERE i.event_id LIKE 'nt02-%'""").query(Double.class).list();
        List<Double> toCompleted = jdbc.sql("""
                SELECT extract(epoch FROM s.completed_at - i.received_at)::float8
                  FROM saga.saga_instance s JOIN messaging.inbox_event i ON i.id = s.source_inbox_event_id
                 WHERE i.event_id LIKE 'nt02-%' AND s.status = 'COMPLETED'""").query(Double.class).list();
        Map<String, Long> erpCalls = new HashMap<>();
        fakeErp.calls().forEach(c -> erpCalls.merge(c.method() + " " + c.path().replaceAll("[A-Z]{2}-\\d+|\\d{3,}",
                "{id}").replaceAll("by-external-ref/.+", "by-external-ref/{ref}"), 1L, Long::sum));

        LoadReport r = new LoadReport("NT-02", "200 orders, one every 1.5 s, against the healthy fake ERP; one hub "
                + "process (consumer, writer, relay roles)")
                .put("orders", ORDERS).put("sagasCompleted", sagas("COMPLETED")).put("sagasOther", sagas("RUNNING")
                        + sagas("NEEDS_ATTENTION") + sagas("COMPENSATED"))
                .put("erpOrders", fakeErp.orders()).put("erpCalls", erpCalls)
                .put("wallSeconds", LoadReport.round(seconds))
                .distribution("receivedToErpOrderCreatedSeconds", toCreated)
                .distribution("receivedToSagaCompletedSeconds", toCompleted);
        for (String step : List.of("ENSURE_CUSTOMER", "CREATE_ORDER", "RESERVE_STOCK", "CONFIRM_ORDER", "WRITE_BACK")) {
            r.distribution("step " + step + " createdToCompletedSeconds", jdbc.sql("""
                    SELECT extract(epoch FROM completed_at - created_at)::float8 FROM saga.saga_step_log
                     WHERE step = :s AND status = 'SUCCEEDED'""").param("s", step).query(Double.class).list());
        }
        r.put("salesforceCompositeCalls", sf.getAllServeEvents().stream()
                        .filter(e -> e.getRequest().getUrl().startsWith(COMPOSITE)).count())
                .put("liveTokensLeft", jdbc.sql("SELECT round(tokens, 1)::float8 FROM salesforce.api_budget "
                        + "WHERE lane = 'LIVE'").query(Double.class).single());
        r.write();
        assertThat(fakeErp.orders()).as("exactly one ERP order per Opportunity").isEqualTo(ORDERS);
        assertThat(r.p95("receivedToErpOrderCreatedSeconds")).as("NFR-06").isLessThanOrEqualTo(30.0);
    }

    private void statusFreshness(HubProcess hub) {
        Map<String, String> erpIdByOpportunity = new HashMap<>();
        for (int n = 1; n <= ORDERS; n++) {
            erpIdByOpportunity.put(opportunity(n), fakeErp.orderId(opportunity(n)));
        }
        assertThat(erpIdByOpportunity.values()).doesNotContainNull();
        List<String> opportunities = erpIdByOpportunity.keySet().stream().sorted().toList();

        sf.resetRequests();
        Map<String, Instant> sentAt = new ConcurrentHashMap<>();
        List<String[]> events = new ArrayList<>(); // opportunity, status, version
        for (int k = 0; k < STATUSES.length; k++) {
            for (String opp : opportunities) {
                if (events.size() == 500) {
                    break;
                }
                events.add(new String[] {opp, STATUSES[k], Long.toString(10 + k)});
            }
        }
        long start = System.nanoTime();
        try (var sqs = TestQueues.client()) {
            String url = sqs.getQueueUrl(b -> b.queueName(TestQueues.EVENTS)).queueUrl();
            for (String[] e : events) {
                String order = erpIdByOpportunity.get(e[0]);
                UUID id = UUID.randomUUID();
                Instant now = Instant.now();
                String body = """
                        {"messageId":"%1$s","eventId":"%1$s","type":"SalesOrderStatusChanged","schemaVersion":1,
                         "occurredAt":"%2$s","correlationId":"%3$s","aggregate":{"type":"sales_order","id":"%4$s"},
                         "payload":{"orderId":"%4$s","externalRef":"%5$s","status":"%6$s","version":%7$s,
                         "occurredAt":"%2$s","causedBy":null}}""".formatted(id, now, UUID.randomUUID(), order, e[0],
                        e[1], e[2]);
                sentAt.put(e[0] + "|" + e[1], now);
                sqs.sendMessage(b -> b.queueUrl(url).messageGroupId("sales-order:" + order).messageBody(body)
                        .messageDeduplicationId(id.toString()));
            }
        }
        double sendSeconds = (System.nanoTime() - start) / 1e9;

        // The writer keeps one pending write per record, so a newer status replaces an older one not yet sent (last
        // value wins): an event counts as delivered when Salesforce shows its status or a later one.
        Map<String, Instant> writtenAt = new HashMap<>();
        Map<String, Instant> deliveredAt = new HashMap<>();
        awaitOrFail(hub, "500 status events reach Salesforce", Duration.ofMinutes(10), () -> {
            collectStatusWrites(writtenAt);
            deliveredAt.clear();
            for (String key : sentAt.keySet()) {
                delivered(key, writtenAt).ifPresent(at -> deliveredAt.put(key, at));
            }
            return deliveredAt.size() == sentAt.size();
        });
        List<Double> latency = sentAt.entrySet().stream()
                .map(e -> Duration.between(e.getValue(), deliveredAt.get(e.getKey())).toMillis() / 1000.0).toList();
        long superseded = sentAt.keySet().stream().filter(k -> !writtenAt.containsKey(k)).count();
        long statusEventsStored = jdbc.sql("""
                SELECT count(*) FROM messaging.inbox_event WHERE source = 'ERP_EVENT'""").query(Long.class).single();

        LoadReport r = new LoadReport("NT-03", "500 SalesOrderStatusChanged events for the NT-02 orders (PICKING, "
                + "SHIPPED, DELIVERED) sent to QUE-03 as fast as one SQS client sends them")
                .put("events", events.size()).put("sendSeconds", LoadReport.round(sendSeconds))
                .put("inboxRowsForStatusEvents", statusEventsStored)
                .put("salesforceCompositeCalls", sf.getAllServeEvents().size())
                .put("statusesSupersededBeforeSending", superseded)
                .distribution("sentToSalesforceShowsItOrLaterSeconds", latency);
        r.write();
        assertThat(r.p95("sentToSalesforceShowsItOrLaterSeconds")).as("NFR-07").isLessThanOrEqualTo(60.0);
    }

    /** The first write of {@code key}'s status or of a later one for the same Opportunity. */
    private static java.util.Optional<Instant> delivered(String key, Map<String, Instant> writtenAt) {
        String opp = key.substring(0, key.indexOf('|'));
        int from = List.of(STATUSES).indexOf(key.substring(key.indexOf('|') + 1));
        return java.util.stream.IntStream.range(from, STATUSES.length)
                .mapToObj(k -> writtenAt.get(opp + "|" + STATUSES[k])).filter(java.util.Objects::nonNull)
                .min(Instant::compareTo);
    }

    /** First time WireMock received each (Opportunity, status) write; a batch carries up to 200 records. */
    private void collectStatusWrites(Map<String, Instant> writtenAt) {
        for (ServeEvent e : sf.getAllServeEvents()) {
            String body = e.getRequest().getBodyAsString();
            if (body == null || !body.contains("SB_ERP_Order_Status__c")) {
                continue;
            }
            Instant at = e.getRequest().getLoggedDate().toInstant();
            for (JsonNode rec : json.readTree(body).path("records")) {
                String status = rec.path("SB_ERP_Order_Status__c").asString("");
                if (!status.isEmpty()) {
                    writtenAt.merge(rec.path("id").asString("") + "|" + status, at,
                            (a, b) -> a.isBefore(b) ? a : b);
                }
            }
        }
    }

    private void awaitOrFail(HubProcess hub, String what, Duration atMost, java.util.concurrent.Callable<Boolean> done) {
        try {
            await(what).atMost(atMost).pollInterval(Duration.ofSeconds(1)).until(done);
        } catch (RuntimeException e) {
            throw new AssertionError(what + " did not happen\n" + diagnostics() + "\n--- hub log ---\n" + hub.tail(), e);
        }
    }
}
