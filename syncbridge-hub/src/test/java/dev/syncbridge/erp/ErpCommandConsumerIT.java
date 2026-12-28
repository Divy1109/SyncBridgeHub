package dev.syncbridge.erp;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import dev.syncbridge.erp.api.CommandOutcome;
import dev.syncbridge.erp.api.CommandOutcome.Status;
import dev.syncbridge.fixtures.AbstractErpIT;
import dev.syncbridge.fixtures.TestQueues;
import dev.syncbridge.platform.domain.ErrorCode;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sqs.model.Message;

/** WF-06 on QUE-01 with the ERP stubbed: one effect per command ID, classification, retry, DLQ, flow switch. */
class ErpCommandConsumerIT extends AbstractErpIT {

    static final String GROUP = "order:006J000000NwTrAIAV";
    static final String ADDRESS = """
            {"street":"14 Harbour Road","city":"Pune","state":"MH","postalCode":"411001","country":"IN"}""";
    static final String ORDER = """
            {"externalRef":"006J000000NwTrAIAV","customerId":"C-000045","currency":"INR","shippingAddress":%s,
             "lines":[{"lineNo":1,"productId":"P-000101","sku":"SKU-PUMP-100","quantity":10,"unitPriceMinor":1250000}]}"""
            .formatted(ADDRESS);

    void erpAnswers(String urlRegex, int status, String body) {
        erp.stubFor(post(urlMatching(urlRegex)).willReturn(aResponse().withStatus(status)
                .withHeader("Content-Type", status < 300 ? "application/json" : "application/problem+json")
                .withBody(body)));
    }

    void pollUntil(java.util.concurrent.Callable<Boolean> done) {
        await().atMost(Duration.ofSeconds(15)).until(() -> {
            poller.pollOnce();
            return done.call();
        });
    }

    long failures(String code) {
        return jdbc.sql("SELECT count(*) FROM messaging.message_failure WHERE source_kind = 'ERP_COMMAND' AND error_code = :c")
                .param("c", code).query(Long.class).single();
    }

    @Test
    void createSalesOrderCallsTheErpOnceWithTheCommandIdAndReportsTheOrderId() { // FR-21, WF-06
        UUID id = UUID.randomUUID();
        erpAnswers("/erp/v1/orders", 201, "{\"id\":\"SO-000123\",\"status\":\"CREATED\",\"version\":1}");
        sendCommand(GROUP, envelope(id, "CreateSalesOrder", "006J000000NwTrAIAV", ORDER));

        pollUntil(() -> outcomes.all().size() == 1);

        CommandOutcome o = outcomes.all().getFirst();
        assertThat(o.status()).isEqualTo(Status.SUCCEEDED);
        assertThat(o.commandId()).isEqualTo(id);
        assertThat(o.result()).containsEntry("orderId", "SO-000123");
        erp.verify(1, postRequestedFor(urlEqualTo("/erp/v1/orders"))
                .withHeader("X-ERP-Api-Key", equalTo(API_KEY))
                .withHeader("Idempotency-Key", equalTo(id.toString()))
                .withHeader("X-Correlation-Id", equalTo("0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80")));
        assertThat(queued(TestQueues.COMMANDS)).isZero();
    }

    @Test
    void duplicateDeliveryReusesTheCommandIdSoTheErpKeepsOneEffect() { // TS-102 ERP half, FC-02
        UUID id = UUID.randomUUID();
        erpAnswers("/erp/v1/orders", 201, "{\"id\":\"SO-000123\",\"status\":\"CREATED\",\"version\":1}");
        String body = envelope(id, "CreateSalesOrder", "006J000000NwTrAIAV", ORDER);
        sendCommand(GROUP, body); // the relay re-sent after a crash: a second message with the same command
        sendCommand(GROUP, body);

        pollUntil(() -> outcomes.all().size() == 2);

        List<LoggedRequest> calls = erp.findAll(postRequestedFor(urlEqualTo("/erp/v1/orders")));
        assertThat(calls).hasSize(2).allSatisfy(r -> assertThat(r.getHeader("Idempotency-Key")).isEqualTo(id.toString()));
        assertThat(outcomes.all()).extracting(CommandOutcome::commandId).containsOnly(id);
        assertThat(queued(TestQueues.COMMANDS)).isZero();
    }

    @Test
    void outOfStockIsReportedAsABusinessRejectionAndTheMessageIsDeleted() { // MSG-03, UC-02
        erpAnswers("/erp/v1/orders/SO-000123/reservations", 409, """
                {"code":"out-of-stock","shortages":[{"sku":"SKU-PUMP-100","requested":10,"available":6}]}""");
        sendCommand(GROUP, envelope(UUID.randomUUID(), "ReserveStock", "006J000000NwTrAIAV",
                "{\"erpOrderId\":\"SO-000123\"}"));

        pollUntil(() -> outcomes.all().size() == 1);

        assertThat(outcomes.all().getFirst()).extracting(CommandOutcome::status, CommandOutcome::code)
                .containsExactly(Status.BUSINESS_REJECTED, ErrorCode.ERP_OUT_OF_STOCK);
        assertThat(queued(TestQueues.COMMANDS)).isZero();
        assertThat(queued(TestQueues.COMMANDS_DLQ)).isZero();
        assertThat(failures("ERP_OUT_OF_STOCK")).as("business answers are not failures").isZero();
    }

    /**
     * {@code url} answers {@code status} for the first {@code times} calls, then {@code then}. Three failures outlast
     * the in-call retry (docs/12 §3.3: 1 call + 2 retries), so the next try is an SQS redelivery.
     */
    private void failFirst(String url, int status, int times,
                           com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder then) {
        for (int i = 0; i < times; i++) {
            erp.stubFor(post(urlEqualTo(url)).inScenario(url).whenScenarioStateIs(i == 0 ? STARTED : "fail-" + i)
                    .willReturn(aResponse().withStatus(status)).willSetStateTo("fail-" + (i + 1)));
        }
        erp.stubFor(post(urlEqualTo(url)).inScenario(url).whenScenarioStateIs("fail-" + times).willReturn(then));
    }

    @Test
    void erpOutageIsRetriedBySqsRedeliveryAndThenSucceeds() { // docs/12 §3.3 outer retry, ENT-13
        UUID id = UUID.randomUUID();
        failFirst("/erp/v1/orders/SO-000123/confirmation", 503, 3, aResponse().withStatus(200)
                .withBody("{\"id\":\"SO-000123\",\"status\":\"CONFIRMED\",\"version\":2}"));
        sendCommand(GROUP, envelope(id, "ConfirmSalesOrder", "006J000000NwTrAIAV",
                "{\"erpOrderId\":\"SO-000123\",\"reservationId\":\"R-000077\"}"));

        pollUntil(() -> outcomes.all().size() == 2);

        assertThat(outcomes.all()).extracting(CommandOutcome::status, CommandOutcome::attempt)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(Status.FAILED_RETRYABLE, 1),
                        org.assertj.core.groups.Tuple.tuple(Status.SUCCEEDED, 2));
        assertThat(failures("ERP_5XX")).as("two retried in the call, one final").isEqualTo(3);
        assertThat(erp.findAll(postRequestedFor(urlEqualTo("/erp/v1/orders/SO-000123/confirmation"))))
                .hasSize(4).extracting(r -> r.getHeader("Idempotency-Key")).containsOnly(id.toString());
        assertThat(queued(TestQueues.COMMANDS)).isZero();
    }

    @Test
    void aRetriedHeadHoldsBackTheRestOfItsGroup() { // CR-04: per-group order through retries
        failFirst("/erp/v1/orders/SO-000123/reservations", 500, 3, aResponse().withStatus(201)
                .withBody("{\"reservationId\":\"R-000077\",\"status\":\"HELD\"}"));
        erpAnswers("/erp/v1/orders/SO-000123/confirmation", 200, "{\"id\":\"SO-000123\",\"status\":\"CONFIRMED\"}");
        sendCommand(GROUP, envelope(UUID.randomUUID(), "ReserveStock", "006J000000NwTrAIAV",
                "{\"erpOrderId\":\"SO-000123\"}"));
        sendCommand(GROUP, envelope(UUID.randomUUID(), "ConfirmSalesOrder", "006J000000NwTrAIAV",
                "{\"erpOrderId\":\"SO-000123\",\"reservationId\":\"R-000077\"}"));

        pollUntil(() -> outcomes.all().stream().filter(o -> o.status() == Status.SUCCEEDED).count() == 2);

        assertThat(erp.getAllServeEvents().reversed()).extracting(e -> e.getRequest().getUrl()
                        .replace("/erp/v1/orders/SO-000123/", "") + "=" + e.getResponse().getStatus())
                .containsExactly("reservations=500", "reservations=500", "reservations=500", "reservations=201",
                        "confirmation=200");
    }

    @Test
    void permanentErrorsGoToTheDlqAtOnceWithAFailureRecord() { // docs/12 §3.3 permanent row
        UUID id = UUID.randomUUID();
        erpAnswers("/erp/v1/orders", 409, "{\"code\":\"order-exists\",\"orderId\":\"SO-000123\",\"matches\":false}");
        sendCommand(GROUP, envelope(id, "CreateSalesOrder", "006J000000NwTrAIAV", ORDER));

        pollUntil(() -> outcomes.all().size() == 1);

        assertThat(outcomes.all().getFirst()).extracting(CommandOutcome::status, CommandOutcome::code)
                .containsExactly(Status.FAILED_PERMANENT, ErrorCode.ERP_ORDER_MISMATCH);
        assertThat(failures("ERP_ORDER_MISMATCH")).isEqualTo(1);
        assertThat(queued(TestQueues.COMMANDS)).isZero();
        List<Message> dead = drain(TestQueues.COMMANDS_DLQ);
        assertThat(dead).hasSize(1);
        assertThat(dead.getFirst().body()).contains(id.toString());
        assertThat(dead.getFirst().messageAttributes().get("failureCode").stringValue()).isEqualTo("ERP_ORDER_MISMATCH");
    }

    @Test
    void poisonGoesToTheDlqWithoutCallingTheErp() { // WF-06 step 1, POISON
        sendCommand(GROUP, "{\"type\":\"CreateSalesOrder\",\"schemaVersion\":1}");

        await().atMost(Duration.ofSeconds(15)).until(() -> {
            poller.pollOnce();
            return queued(TestQueues.COMMANDS) == 0;
        });

        assertThat(erp.getAllServeEvents()).isEmpty();
        assertThat(outcomes.all()).isEmpty();
        assertThat(failures("DESERIALIZATION_FAILED")).isEqualTo(1);
        assertThat(drain(TestQueues.COMMANDS_DLQ)).hasSize(1);
    }

    @Test
    void aFailedOutcomeTransactionLeavesTheMessageForRedelivery() { // TX-05: delete only after commit
        UUID id = UUID.randomUUID();
        erpAnswers("/erp/v1/reservations/R-000077/release", 200, "{\"reservationId\":\"R-000077\",\"status\":\"RELEASED\"}");
        outcomes.failNext(1);
        sendCommand(GROUP, envelope(id, "ReleaseReservation", "006J000000NwTrAIAV", "{\"reservationId\":\"R-000077\"}"));

        pollUntil(() -> outcomes.all().size() == 1);

        assertThat(outcomes.all().getFirst().attempt()).isEqualTo(2);
        assertThat(failures("INTERNAL")).isEqualTo(1);
        assertThat(erp.findAll(postRequestedFor(urlEqualTo("/erp/v1/reservations/R-000077/release"))))
                .hasSize(2).extracting(r -> r.getHeader("Idempotency-Key")).containsOnly(id.toString());
    }

    @Test
    void pausedErpDispatchReceivesNothing() { // flow erp-dispatch, FR-33
        pauseDispatch();
        sendCommand(GROUP, envelope(UUID.randomUUID(), "ReserveStock", "006J000000NwTrAIAV",
                "{\"erpOrderId\":\"SO-000123\"}"));

        assertThat(poller.pollOnce()).isZero();

        assertThat(queued(TestQueues.COMMANDS)).isEqualTo(1);
        assertThat(erp.getAllServeEvents()).isEmpty();
    }

    @Test
    void addressUpdateSendsIfMatchAndAMismatchReportsTheCurrentCustomer() { // MSG-07 (docs/12 §3.4)
        erp.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo(
                        "/erp/v1/customers/C-000045/shipping-address")).withHeader("If-Match", equalTo("\"3\""))
                .willReturn(aResponse().withStatus(412).withBody(
                        "{\"code\":\"version-mismatch\",\"current\":{\"id\":\"C-000045\",\"version\":4}}")));
        sendCommand("customer:001J000000NwTrAIAQ", envelope(UUID.randomUUID(), "UpsertCustomerAddress",
                "001J000000NwTrAIAQ", "{\"erpCustomerId\":\"C-000045\",\"address\":" + ADDRESS
                        + ",\"expectedVersion\":3}"));

        pollUntil(() -> outcomes.all().size() == 1);

        assertThat(outcomes.all().getFirst()).extracting(CommandOutcome::status, CommandOutcome::code,
                CommandOutcome::result).containsExactly(Status.BUSINESS_REJECTED, ErrorCode.ERP_VERSION_MISMATCH,
                Map.of("customerId", "C-000045", "version", "4"));
        erp.verify(com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor(
                urlEqualTo("/erp/v1/customers/C-000045/shipping-address")).withHeader("Idempotency-Key",
                matching("[0-9a-f-]{36}")));
    }
}
