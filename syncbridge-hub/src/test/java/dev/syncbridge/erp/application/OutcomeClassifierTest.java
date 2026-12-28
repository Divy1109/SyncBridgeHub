package dev.syncbridge.erp.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.erp.api.CommandOutcome;
import dev.syncbridge.erp.api.CommandOutcome.Status;
import dev.syncbridge.erp.api.ErpCommandType;
import dev.syncbridge.erp.port.ErpClient.ErpResponse;
import dev.syncbridge.erp.port.ErpClient.ErpUnavailableException;
import dev.syncbridge.platform.domain.ErrorCode;
import java.net.http.HttpTimeoutException;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

/** docs/12 §3.4 command → outcome table and the ERP rows of the docs/13 §3.2 error catalogue. */
class OutcomeClassifierTest {

    final JsonMapper json = JsonMapper.builder().build();
    final OutcomeClassifier classifier = new OutcomeClassifier(json);
    final ErpCommand command = new ErpCommand(UUID.fromString("0193b8e2-7d11-7000-8000-0000000000c2"),
            UUID.fromString("0193b8e2-7d11-7000-8000-0000000000c2"), ErpCommandType.CREATE_SALES_ORDER, 1, null,
            "saga:x:CREATE_ORDER:1", null, "006J000000NwTrAIAV", json.createObjectNode());

    CommandOutcome classify(int status, String body) {
        return classifier.classify(command, new ErpResponse(status, body), 1);
    }

    @Test
    void successCarriesTheErpIdentifiersTheOwnerNeeds() {
        CommandOutcome o = classify(201, "{\"id\":\"SO-000123\",\"status\":\"CREATED\",\"version\":1}");
        CommandOutcome r = classify(201, "{\"reservationId\":\"R-000077\",\"status\":\"HELD\"}");
        CommandOutcome c = classify(200, "{\"id\":\"C-000045\",\"version\":3}");

        assertThat(o.status()).isEqualTo(Status.SUCCEEDED);
        assertThat(o.result()).containsEntry("orderId", "SO-000123").containsEntry("version", "1");
        assertThat(r.result()).containsEntry("reservationId", "R-000077");
        assertThat(c.result()).containsEntry("customerId", "C-000045").containsEntry("version", "3");
        assertThat(o.commandId()).isEqualTo(command.commandId());
        assertThat(o.causationRef()).isEqualTo("saga:x:CREATE_ORDER:1");
    }

    @Test
    void orderExistsIsSuccessOnlyWhenItMatches() { // MSG-02 row, ERP_ORDER_MISMATCH
        CommandOutcome same = classify(409, "{\"code\":\"order-exists\",\"orderId\":\"SO-000123\",\"matches\":true}");
        CommandOutcome other = classify(409, "{\"code\":\"order-exists\",\"orderId\":\"SO-000123\",\"matches\":false}");

        assertThat(same.status()).isEqualTo(Status.SUCCEEDED);
        assertThat(same.result()).containsEntry("orderId", "SO-000123");
        assertThat(other.status()).isEqualTo(Status.FAILED_PERMANENT);
        assertThat(other.code()).isEqualTo(ErrorCode.ERP_ORDER_MISMATCH);
    }

    @Test
    void outOfStockIsABusinessRejectionWithAReadableReason() { // MSG-03 row, UC-02
        CommandOutcome o = classify(409, """
                {"code":"out-of-stock","shortages":[{"sku":"SKU-PUMP-100","requested":10,"available":6}]}""");

        assertThat(o.status()).isEqualTo(Status.BUSINESS_REJECTED);
        assertThat(o.code()).isEqualTo(ErrorCode.ERP_OUT_OF_STOCK);
        assertThat(o.detail()).isEqualTo("Insufficient stock for SKU-PUMP-100 (requested 10, available 6)");
    }

    @Test
    void versionMismatchReturnsTheCurrentErpCustomer() { // MSG-07 row: the 412 body is the re-read (docs/12 §3.4)
        CommandOutcome o = classify(412, """
                {"code":"version-mismatch","current":{"id":"C-000045","externalRef":"001J000000NwTrAIAQ",
                 "shippingAddress":{"street":"22 Canal Lane","city":"Nagpur","state":"MH","postalCode":"440001",
                 "country":"IN"},"version":4}}""");

        assertThat(o.status()).isEqualTo(Status.BUSINESS_REJECTED);
        assertThat(o.code()).isEqualTo(ErrorCode.ERP_VERSION_MISMATCH);
        assertThat(o.result()).isEqualTo(Map.of("customerId", "C-000045", "externalRef", "001J000000NwTrAIAQ",
                "version", "4", "shippingAddress.street", "22 Canal Lane", "shippingAddress.city", "Nagpur",
                "shippingAddress.state", "MH", "shippingAddress.postalCode", "440001", "shippingAddress.country",
                "IN"));
    }

    @ParameterizedTest
    @CsvSource({
            "409, invalid-state, BUSINESS_REJECTED, ERP_INVALID_STATE",
            "404, not-found, FAILED_PERMANENT, ERP_NOT_FOUND",
            "400, validation-failed, FAILED_PERMANENT, ERP_VALIDATION",
            "422, unknown-product, FAILED_PERMANENT, ERP_VALIDATION",
            "422, unknown-customer, FAILED_PERMANENT, ERP_VALIDATION",
            "422, idempotency-key-reused, FAILED_PERMANENT, ERP_VALIDATION",
            "429, too-many-requests, FAILED_RETRYABLE, ERP_429",
            "500, internal, FAILED_RETRYABLE, ERP_5XX",
            "503, unavailable, FAILED_RETRYABLE, ERP_5XX"})
    void errorAnswersFollowTheCatalogue(int status, String code, Status expected, ErrorCode expectedCode) {
        CommandOutcome o = classify(status, "{\"code\":\"" + code + "\",\"detail\":\"x\"}");

        assertThat(o.status()).isEqualTo(expected);
        assertThat(o.code()).isEqualTo(expectedCode);
        assertThat(o.detail()).startsWith("HTTP " + status + " " + code);
    }

    @Test
    void noAnswerIsRetryableAndATimeoutIsNamedSo() {
        CommandOutcome timeout = classifier.unavailable(command,
                new ErpUnavailableException("createSalesOrder timed out", true, new HttpTimeoutException("t")), 2);
        CommandOutcome refused = classifier.unavailable(command,
                new ErpUnavailableException("createSalesOrder failed", false, new java.net.ConnectException()), 1);

        assertThat(timeout.status()).isEqualTo(Status.FAILED_RETRYABLE);
        assertThat(timeout.code()).isEqualTo(ErrorCode.ERP_TIMEOUT);
        assertThat(timeout.attempt()).isEqualTo(2);
        assertThat(refused.code()).isEqualTo(ErrorCode.ERP_5XX);
    }

    @Test
    void aNonJsonErrorBodyIsStillClassifiedByStatus() {
        assertThat(classify(502, "<html>Bad gateway</html>").code()).isEqualTo(ErrorCode.ERP_5XX);
        assertThat(classify(200, "").status()).isEqualTo(Status.SUCCEEDED);
    }
}
