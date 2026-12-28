package dev.syncbridge.saga.domain;

import org.jspecify.annotations.Nullable;

/**
 * ENT-10 {@code context}: the order snapshot (absent for a rejected order) and what the ERP returned so far;
 * {@code failureMessage} is what C0 writes to {@code SB_Sync_Message__c}.
 */
public record OrderSagaContext(int schemaVersion, @Nullable SagaOrder order, @Nullable String erpCustomerId,
                               @Nullable String erpOrderId, @Nullable String reservationId,
                               @Nullable String failureMessage) {

    public static OrderSagaContext of(SagaOrder order) {
        return new OrderSagaContext(1, order, null, null, null, null);
    }

    public static OrderSagaContext rejected(String failureMessage) {
        return new OrderSagaContext(1, null, null, null, null, failureMessage);
    }

    public OrderSagaContext withErpCustomerId(String id) {
        return new OrderSagaContext(schemaVersion, order, id, erpOrderId, reservationId, failureMessage);
    }

    public OrderSagaContext withErpOrderId(String id) {
        return new OrderSagaContext(schemaVersion, order, erpCustomerId, id, reservationId, failureMessage);
    }

    public OrderSagaContext withReservationId(String id) {
        return new OrderSagaContext(schemaVersion, order, erpCustomerId, erpOrderId, id, failureMessage);
    }

    public OrderSagaContext withFailureMessage(String message) {
        return new OrderSagaContext(schemaVersion, order, erpCustomerId, erpOrderId, reservationId, message);
    }
}
