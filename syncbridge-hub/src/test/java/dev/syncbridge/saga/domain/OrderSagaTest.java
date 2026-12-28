package dev.syncbridge.saga.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderSagaTest {

    private static final UUID ID = UUID.fromString("0193b8e2-7d02-7b3c-8d11-5a6b7c8d9e01");
    private static final SagaOrder ORDER = new SagaOrder("006J000000NwTrAIAV", "001J000000NwTrAIAQ",
            "Northwind Traders", new SagaOrder.Address("14 Harbour Road", "Pune", "MH", "411001", "IN"), "INR",
            13_220_000L, List.of(new SagaOrder.Line(1, "SKU-PUMP-100", "P-000101", 10, 1_250_000L, 12_500_000L),
                    new SagaOrder.Line(2, "SKU-VALVE-020", "P-000102", 4, 180_000L, 720_000L)),
            UUID.fromString("0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80"));

    private static OrderSaga.Decision start() {
        return OrderSaga.start(ID, ORDER, 7L, true);
    }

    @Test
    void forwardPathRunsS1ToS5AndPassesThePivotAtConfirmation() { // TS-001 path, docs/13 §4.1
        OrderSaga.Decision d = start();
        assertThat(d.saga().status()).isEqualTo(SagaStatus.RUNNING);
        assertThat(d.dispatch()).isEqualTo(SagaStep.ENSURE_CUSTOMER);
        d = OrderSaga.succeeded(d.saga(), SagaStep.ENSURE_CUSTOMER, Map.of("customerId", "C-000045"));
        assertThat(d.dispatch()).isEqualTo(SagaStep.CREATE_ORDER);
        d = OrderSaga.succeeded(d.saga(), SagaStep.CREATE_ORDER, Map.of("orderId", "SO-000123"));
        d = OrderSaga.succeeded(d.saga(), SagaStep.RESERVE_STOCK, Map.of("reservationId", "R-000077"));
        assertThat(d.saga().pivotPassed()).isFalse();
        d = OrderSaga.succeeded(d.saga(), SagaStep.CONFIRM_ORDER, Map.of("status", "CONFIRMED"));
        assertThat(d.saga().pivotPassed()).isTrue();
        assertThat(d.dispatch()).isEqualTo(SagaStep.WRITE_BACK);
        d = OrderSaga.succeeded(d.saga(), SagaStep.WRITE_BACK, Map.of());
        assertThat(d.saga().status()).isEqualTo(SagaStatus.COMPLETED);
        assertThat(d.dispatch()).isNull();
        assertThat(d.saga().context()).extracting(OrderSagaContext::erpCustomerId, OrderSagaContext::erpOrderId,
                OrderSagaContext::reservationId).containsExactly("C-000045", "SO-000123", "R-000077");
    }

    @Test
    void outOfStockCancelsTheOrderThenReportsFailure() { // UC-02, docs/13 §4.1 S3 row
        OrderSaga.Decision d = OrderSaga.succeeded(start().saga(), SagaStep.ENSURE_CUSTOMER,
                Map.of("customerId", "C-000045"));
        d = OrderSaga.succeeded(d.saga(), SagaStep.CREATE_ORDER, Map.of("orderId", "SO-000123"));
        d = OrderSaga.failed(d.saga(), SagaStep.RESERVE_STOCK, "ERP_OUT_OF_STOCK", "Insufficient stock.");
        assertThat(d.saga().status()).isEqualTo(SagaStatus.COMPENSATING);
        assertThat(d.dispatch()).isEqualTo(SagaStep.CANCEL_ORDER);
        assertThat(d.saga().failureReason()).isEqualTo("ERP_OUT_OF_STOCK");
        d = OrderSaga.succeeded(d.saga(), SagaStep.CANCEL_ORDER, Map.of());
        assertThat(d.dispatch()).isEqualTo(SagaStep.WRITE_BACK_FAILURE);
        d = OrderSaga.succeeded(d.saga(), SagaStep.WRITE_BACK_FAILURE, Map.of());
        assertThat(d.saga().status()).isEqualTo(SagaStatus.COMPENSATED);
    }

    @Test
    void rejectedConfirmationReleasesStockBeforeCancelling() { // docs/13 §4.1 S4 row: C3 → C2 → C0
        OrderSaga.Decision d = OrderSaga.succeeded(start().saga(), SagaStep.ENSURE_CUSTOMER,
                Map.of("customerId", "C-000045"));
        d = OrderSaga.succeeded(d.saga(), SagaStep.CREATE_ORDER, Map.of("orderId", "SO-000123"));
        d = OrderSaga.succeeded(d.saga(), SagaStep.RESERVE_STOCK, Map.of("reservationId", "R-000077"));
        d = OrderSaga.failed(d.saga(), SagaStep.CONFIRM_ORDER, "ERP_INVALID_STATE", "Not confirmed.");
        assertThat(d.dispatch()).isEqualTo(SagaStep.RELEASE_STOCK);
        d = OrderSaga.succeeded(d.saga(), SagaStep.RELEASE_STOCK, Map.of());
        assertThat(d.dispatch()).isEqualTo(SagaStep.CANCEL_ORDER);
    }

    @Test
    void failureAfterThePivotNeedsAnOperatorInsteadOfCompensating() { // INV-04, docs/13 §4.1
        OrderSaga.Decision d = OrderSaga.succeeded(start().saga(), SagaStep.ENSURE_CUSTOMER,
                Map.of("customerId", "C-000045"));
        d = OrderSaga.succeeded(d.saga(), SagaStep.CREATE_ORDER, Map.of("orderId", "SO-000123"));
        d = OrderSaga.succeeded(d.saga(), SagaStep.RESERVE_STOCK, Map.of("reservationId", "R-000077"));
        d = OrderSaga.succeeded(d.saga(), SagaStep.CONFIRM_ORDER, Map.of());
        d = OrderSaga.failed(d.saga(), SagaStep.WRITE_BACK, "FIELD_CUSTOM_VALIDATION_EXCEPTION", "-");
        assertThat(d.saga().status()).isEqualTo(SagaStatus.NEEDS_ATTENTION);
        assertThat(d.saga().pivotPassed()).isTrue();
        assertThat(d.dispatch()).isNull();
        assertThat(d.saga().attentionReason()).contains("WRITE_BACK");
    }

    @Test
    void rejectedOrderRunsOnlyTheFailureWriteBack() { // TS-002, BR-02
        OrderSaga.Decision d = OrderSaga.rejected(ID, "006J000000NwTrAIAV", ORDER.correlationId(),
                "MAPPING_MISSING: lines[1].productId", "Order not sent to the ERP.", 7L);
        assertThat(d.saga().status()).isEqualTo(SagaStatus.COMPENSATING);
        assertThat(d.dispatch()).isEqualTo(SagaStep.WRITE_BACK_FAILURE);
        assertThat(d.saga().context().order()).isNull();
        d = OrderSaga.succeeded(d.saga(), SagaStep.WRITE_BACK_FAILURE, Map.of());
        assertThat(d.saga().status()).isEqualTo(SagaStatus.COMPENSATED);
    }

    @Test
    void outcomeForAStepTheSagaIsNotWaitingForIsRefused() { // WF-06 late outcome
        OrderSaga.Decision d = start();
        assertThatThrownBy(() -> OrderSaga.succeeded(d.saga(), SagaStep.CREATE_ORDER, Map.of("orderId", "SO-1")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void pausedFlowLeavesANewSagaStarted() { // WF-03 flow switch
        assertThat(OrderSaga.start(ID, ORDER, 7L, false).saga().status()).isEqualTo(SagaStatus.STARTED);
    }

    @Test
    void overdueStepNeedsAttentionAndALateSuccessResumes() { // WF-14, FC-26
        OrderSaga.Decision d = OrderSaga.succeeded(start().saga(), SagaStep.ENSURE_CUSTOMER,
                Map.of("customerId", "C-000045"));
        SagaInstance stuck = OrderSaga.overdue(d.saga());
        assertThat(stuck.status()).isEqualTo(SagaStatus.NEEDS_ATTENTION);
        assertThat(stuck.attentionReason()).isEqualTo("STEP_DEADLINE_EXCEEDED:CREATE_ORDER");
        OrderSaga.Decision late = OrderSaga.succeeded(stuck, SagaStep.CREATE_ORDER, Map.of("orderId", "SO-000123"));
        assertThat(late.saga().status()).isEqualTo(SagaStatus.RUNNING);
        assertThat(late.saga().attentionReason()).isNull();
        assertThat(late.dispatch()).isEqualTo(SagaStep.RESERVE_STOCK);
    }

    @Test
    void retryReturnsToRunningOrCompensatingForTheCurrentStep() { // API-13
        SagaInstance forward = OrderSaga.overdue(start().saga());
        assertThat(OrderSaga.retry(forward)).extracting(r -> r.saga().status(), OrderSaga.Decision::dispatch)
                .containsExactly(SagaStatus.RUNNING, SagaStep.ENSURE_CUSTOMER);
        OrderSaga.Decision d = OrderSaga.succeeded(start().saga(), SagaStep.ENSURE_CUSTOMER,
                Map.of("customerId", "C-000045"));
        d = OrderSaga.succeeded(d.saga(), SagaStep.CREATE_ORDER, Map.of("orderId", "SO-000123"));
        d = OrderSaga.failed(d.saga(), SagaStep.RESERVE_STOCK, "ERP_OUT_OF_STOCK", "Insufficient stock.");
        SagaInstance c2Stuck = OrderSaga.overdue(d.saga());
        assertThat(OrderSaga.retry(c2Stuck)).extracting(r -> r.saga().status(), OrderSaga.Decision::dispatch)
                .containsExactly(SagaStatus.COMPENSATING, SagaStep.CANCEL_ORDER);
    }

    @Test
    void forcedCompensationUndoesCompletedStepsInReverseAndNeverAfterThePivot() { // API-14, INV-04
        OrderSaga.Decision d = OrderSaga.succeeded(start().saga(), SagaStep.ENSURE_CUSTOMER,
                Map.of("customerId", "C-000045"));
        d = OrderSaga.succeeded(d.saga(), SagaStep.CREATE_ORDER, Map.of("orderId", "SO-000123"));
        d = OrderSaga.succeeded(d.saga(), SagaStep.RESERVE_STOCK, Map.of("reservationId", "R-000077"));
        OrderSaga.Decision forced = OrderSaga.forceCompensation(d.saga(), "customer cancelled");
        assertThat(forced.saga().status()).isEqualTo(SagaStatus.COMPENSATING);
        assertThat(forced.dispatch()).as("C3 first").isEqualTo(SagaStep.RELEASE_STOCK);
        assertThat(forced.saga().failureReason()).isEqualTo("COMPENSATION_FORCED: customer cancelled");
        assertThatThrownBy(() -> OrderSaga.forceCompensation(forced.saga(), "again"))
                .isInstanceOf(IllegalStateException.class);
        OrderSaga.Decision confirmed = OrderSaga.succeeded(d.saga(), SagaStep.CONFIRM_ORDER, Map.of());
        assertThatThrownBy(() -> OrderSaga.forceCompensation(confirmed.saga(), "too late"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("pivot");
    }
}
