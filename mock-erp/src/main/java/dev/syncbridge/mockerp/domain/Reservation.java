package dev.syncbridge.mockerp.domain;

import java.util.List;

/** ERP-07: all-or-nothing stock hold for one order. */
public record Reservation(String reservationId, String orderId, String status, List<ReservedLine> lines) {

    public record ReservedLine(String productId, int quantity) {
    }
}
