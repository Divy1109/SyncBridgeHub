package dev.syncbridge.erp.api;

import java.util.Arrays;
import java.util.Optional;

/** Commands on QUE-01 (docs/12 §4.3, MSG-01–07); {@link #wireName} is the envelope {@code type}. */
public enum ErpCommandType {
    ENSURE_CUSTOMER("EnsureCustomer"),
    CREATE_SALES_ORDER("CreateSalesOrder"),
    RESERVE_STOCK("ReserveStock"),
    CONFIRM_SALES_ORDER("ConfirmSalesOrder"),
    RELEASE_RESERVATION("ReleaseReservation"),
    CANCEL_SALES_ORDER("CancelSalesOrder"),
    UPSERT_CUSTOMER_ADDRESS("UpsertCustomerAddress");

    private final String wireName;

    ErpCommandType(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }

    public static Optional<ErpCommandType> fromWire(String name) {
        return Arrays.stream(values()).filter(t -> t.wireName.equals(name)).findFirst();
    }
}
