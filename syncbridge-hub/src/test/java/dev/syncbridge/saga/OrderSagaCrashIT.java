package dev.syncbridge.saga;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.fixtures.AbstractErpFailureIT;
import dev.syncbridge.fixtures.ChildHubs;
import dev.syncbridge.fixtures.CompositeEcho;
import dev.syncbridge.fixtures.FakeErp.Fault;
import dev.syncbridge.fixtures.FakeErp.Kind;
import dev.syncbridge.fixtures.HubProcess;
import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.fixtures.TestDatabase;
import dev.syncbridge.fixtures.TestQueues;
import java.time.Duration;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/**
 * FC-01: the hub is killed with {@code SIGKILL} at each saga step — after the ERP has acted on the step's command but
 * before the hub has recorded the answer (the ERP holds its reply), or while the Salesforce write-back is on the wire —
 * then a fresh hub process finishes the saga from the database and the queues alone.
 */
class OrderSagaCrashIT extends AbstractErpFailureIT {

    private static final String CONFIRM = "/erp/v1/orders/[^/]+/confirmation";

    /** Where the first hub dies, and what the ERP must show at that moment. */
    enum CrashPoint {
        S1_ENSURE_CUSTOMER("ENSURE_CUSTOMER", "PUT", "/erp/v1/customers/by-external-ref/.+", false),
        S2_CREATE_ORDER("CREATE_ORDER", "POST", "/erp/v1/orders", false),
        S3_RESERVE_STOCK("RESERVE_STOCK", "POST", "/erp/v1/orders/[^/]+/reservations", false),
        S4_CONFIRM_ORDER("CONFIRM_ORDER", "POST", CONFIRM, false),
        S5_WRITE_BACK("WRITE_BACK", null, null, false),
        C3_RELEASE_STOCK("RELEASE_STOCK", "POST", "/erp/v1/reservations/[^/]+/release", true),
        C2_CANCEL_ORDER("CANCEL_ORDER", "POST", "/erp/v1/orders/[^/]+/cancellation", true);

        final String step;
        final String method;
        final String path;
        final boolean compensates;

        CrashPoint(String step, String method, String path, boolean compensates) {
            this.step = step;
            this.method = method;
            this.path = path;
            this.compensates = compensates;
        }
    }

    @BeforeAll
    static void prepare() {
        commandVisibility("2"); // a dead consumer's message comes back in 2 s instead of 60 s
    }

    @AfterAll
    static void restore() {
        commandVisibility("60");
    }

    private static void commandVisibility(String seconds) {
        try (var sqs = TestQueues.client()) {
            String url = sqs.getQueueUrl(b -> b.queueName(TestQueues.COMMANDS)).queueUrl();
            sqs.setQueueAttributes(b -> b.queueUrl(url).attributes(Map.of(QueueAttributeName.VISIBILITY_TIMEOUT,
                    seconds)));
        }
    }

    private HubProcess hub(String name) {
        return ChildHubs.start(name, TestDatabase.jdbcUrl(), fakeErp, sf);
    }

    private boolean stepOnTheWire(CrashPoint p) {
        String latest = latestStepStatus(p.step);
        if (!latest.equals("DISPATCHED")) {
            return false;
        }
        return switch (p) {
            case S1_ENSURE_CUSTOMER -> fakeErp.customers() == 1;
            case S2_CREATE_ORDER -> fakeErp.orders() == 1;
            case S3_RESERVE_STOCK -> fakeErp.reservations() == 1;
            case S4_CONFIRM_ORDER -> fakeErp.orders("CONFIRMED") == 1;
            case C3_RELEASE_STOCK -> fakeErp.reservations("RELEASED") == 1;
            case C2_CANCEL_ORDER -> fakeErp.orders("CANCELLED") == 1;
            case S5_WRITE_BACK -> jdbc.sql("""
                    SELECT count(*) FROM sfwriter.sf_write_request
                     WHERE status = 'IN_FLIGHT' AND fields->>'SB_ERP_Order_Id__c' IS NOT NULL""")
                    .query(Long.class).single() == 1;
        };
    }

    private void until(String what, Duration atMost, HubProcess hub, Supplier<Boolean> done) {
        try {
            await(what).atMost(atMost).pollInterval(Duration.ofMillis(25)).until(done::get);
        } catch (RuntimeException e) {
            throw new AssertionError(what + " did not happen\n" + diagnostics() + "\n" + hub.threadDump()
                    + "\n--- hub log ---\n" + hub.tail(), e);
        }
    }

    private void faults(CrashPoint p, boolean firstRun) {
        fakeErp.clearFaults();
        sf.resetMappings();
        if (p.compensates) {
            fakeErp.fault(Fault.of("POST", CONFIRM, Kind.HTTP_422, -1));
        }
        if (firstRun && p.method != null) {
            fakeErp.fault(Fault.of(p.method, p.path, Kind.COMMIT_THEN_HOLD, 1));
        }
        sf.stubFor(patch(urlEqualTo(COMPOSITE)).atPriority(5)
                .willReturn(aResponse().withTransformers(CompositeEcho.NAME)));
        if (firstRun && p == CrashPoint.S5_WRITE_BACK) {
            sf.stubFor(patch(urlEqualTo(COMPOSITE)).atPriority(1).withRequestBody(containing("SB_ERP_Order_Id__c"))
                    .willReturn(aResponse().withTransformers(CompositeEcho.NAME).withFixedDelay(30_000)));
        }
    }

    @ParameterizedTest(name = "killed at {0}")
    @EnumSource(CrashPoint.class)
    void killAtEachStepProducesExactlyOneOrder(CrashPoint p) { // TS-101, FC-01, FR-17, NFR-01, NFR-04
        faults(p, true);
        storeOrderEvent("pe-crash-" + p.name(), Northwind.WORKED_SNAPSHOT_JSON);

        try (HubProcess first = hub("crash-" + p.name() + "-1")) {
            until("step " + p.step + " on the wire", Duration.ofSeconds(60), first, () -> stepOnTheWire(p));
            first.kill();
        }
        faults(p, false);
        fakeErp.releaseHolds();
        String terminal = p.compensates ? "COMPENSATED" : "COMPLETED";
        try (HubProcess second = hub("crash-" + p.name() + "-2")) {
            until("saga " + terminal + " after the restart", Duration.ofSeconds(90), second,
                    () -> sagaStatus().equals(terminal) && jdbc.sql("""
                            SELECT count(*) FROM sfwriter.sf_write_request WHERE status IN ('PENDING','IN_FLIGHT')""")
                            .query(Long.class).single() == 0);
        }

        assertThat(fakeErp.customers()).as("one ERP customer").isEqualTo(1);
        assertThat(fakeErp.orders()).as("one ERP order").isEqualTo(1);
        assertThat(fakeErp.reservations()).as("one reservation").isEqualTo(1);
        if (p.compensates) {
            assertThat(fakeErp.orderStatus(Northwind.OPPORTUNITY_WORKED)).isEqualTo("CANCELLED");
            assertThat(fakeErp.reservations("RELEASED")).isEqualTo(1);
        } else {
            assertThat(fakeErp.orderStatus(Northwind.OPPORTUNITY_WORKED)).isEqualTo("CONFIRMED");
            assertThat(fakeErp.reservations("CONSUMED")).as("consumed by the confirmation").isEqualTo(1);
        }
        if (p.method != null) {
            assertThat(fakeErp.calls().stream().filter(c -> c.method().equals(p.method) && c.path().matches(p.path))
                    .map(c -> c.idempotencyKey()).distinct()).as("the retry reused the command ID").hasSize(1);
        }
        String field = p.compensates ? "SB_Sync_Message__c" : "SB_ERP_Order_Id__c";
        assertThat(jdbc.sql("""
                SELECT DISTINCT fields->>'SB_Sync_Status__c' || ':' || (fields->>:f) FROM sfwriter.sf_write_request
                 WHERE status = 'SUCCEEDED' AND record_key = :opp AND fields->>:f IS NOT NULL""")
                .param("f", field).param("opp", Northwind.OPPORTUNITY_WORKED).query(String.class).list())
                .as("Salesforce holds one outcome value").singleElement().asString()
                .startsWith(p.compensates ? "FAILED:" : "SYNCED:SO-");
    }
}
