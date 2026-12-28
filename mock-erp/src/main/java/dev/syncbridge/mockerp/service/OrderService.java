package dev.syncbridge.mockerp.service;

import dev.syncbridge.mockerp.domain.Address;
import dev.syncbridge.mockerp.domain.ErpProblem;
import dev.syncbridge.mockerp.domain.OrderLine;
import dev.syncbridge.mockerp.domain.Reservation;
import dev.syncbridge.mockerp.domain.SalesOrder;
import dev.syncbridge.mockerp.persistence.CatalogueRepository;
import dev.syncbridge.mockerp.persistence.CustomerRepository;
import dev.syncbridge.mockerp.persistence.OrderRepository;
import dev.syncbridge.mockerp.persistence.ReservationRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** ERPAPI-04–10 and ERPADM-04 (docs/12 §3.2). Every mutation runs under the idempotency record of its key. */
@Service
public class OrderService {

    public record Line(int lineNo, String productId, String sku, int quantity, long unitPriceMinor) {
    }

    public record CreateOrder(String externalRef, String customerId, String currency, Address shippingAddress,
                              List<Line> lines) {
    }

    private final OrderRepository orders;
    private final ReservationRepository reservations;
    private final CatalogueRepository catalogue;
    private final CustomerRepository customers;
    private final IdempotencyService idempotency;
    private final ErpEvents events;

    public OrderService(OrderRepository orders, ReservationRepository reservations, CatalogueRepository catalogue,
                        CustomerRepository customers, IdempotencyService idempotency, ErpEvents events) {
        this.orders = orders;
        this.reservations = reservations;
        this.catalogue = catalogue;
        this.customers = customers;
        this.idempotency = idempotency;
        this.events = events;
    }

    /** ERPAPI-04: one order per external reference; a second one answers {@code 409 order-exists} with {@code matches}. */
    public IdempotencyService.Response create(UUID key, CreateOrder r) {
        return idempotency.execute(key, "POST /orders", r, () -> {
            if (customers.findById(r.customerId()).isEmpty()) {
                throw new ErpProblem(422, "unknown-customer", "Customer " + r.customerId() + " does not exist");
            }
            Map<String, String> skus = catalogue.activeSkus(r.lines().stream().map(Line::productId).toList());
            for (Line l : r.lines()) {
                if (!l.sku().equals(skus.get(l.productId()))) {
                    throw new ErpProblem(422, "unknown-product", "Product " + l.productId() + " / " + l.sku()
                            + " is not an active ERP product", Map.of("productId", l.productId(), "sku", l.sku()));
                }
            }
            List<OrderLine> lines = new ArrayList<>();
            long total = 0;
            for (Line l : r.lines()) {
                long lineTotal = Math.multiplyExact((long) l.quantity(), l.unitPriceMinor());
                total = Math.addExact(total, lineTotal);
                lines.add(new OrderLine(l.lineNo(), l.productId(), l.sku(), l.quantity(), l.unitPriceMinor(),
                        lineTotal));
            }
            String id = orders.insertHeader(r.externalRef(), r.customerId(), r.currency(), total, r.shippingAddress())
                    .orElse(null);
            if (id == null) {
                SalesOrder existing = orders.findByExternalRef(r.externalRef()).orElseThrow();
                boolean matches = existing.customerId().equals(r.customerId())
                        && existing.currency().equals(r.currency()) && existing.totalMinor() == total
                        && existing.lines().equals(lines);
                throw new ErpProblem(409, "order-exists", "Order " + existing.id() + " already exists for "
                        + r.externalRef(), Map.of("orderId", existing.id(), "matches", matches));
            }
            lines.forEach(l -> orders.insertLine(id, l));
            return new IdempotencyService.Response(201, orders.findById(id).orElseThrow());
        });
    }

    @Transactional(readOnly = true)
    public SalesOrder get(String id) {
        return orders.findById(id).orElseThrow(() -> notFound("Order", id));
    }

    @Transactional(readOnly = true)
    public List<SalesOrder> findByExternalRef(String externalRef) {
        return orders.findByExternalRef(externalRef).map(List::of).orElse(List.of());
    }

    /** ERPAPI-07: all-or-nothing hold; {@code 409 out-of-stock} lists every shortage. */
    public IdempotencyService.Response reserve(UUID key, String orderId) {
        return idempotency.execute(key, "POST /orders/" + orderId + "/reservations", Map.of(), () -> {
            SalesOrder o = orders.lockById(orderId).orElseThrow(() -> notFound("Order", orderId));
            if (o.reservation() != null) {
                if ("HELD".equals(o.reservation().status())) {
                    return new IdempotencyService.Response(200, o.reservation());
                }
                throw invalidState("Order " + orderId + " already had reservation " + o.reservation().reservationId()
                        + " (" + o.reservation().status() + ")");
            }
            if (!"CREATED".equals(o.status())) {
                throw invalidState("Order " + orderId + " is " + o.status());
            }
            Map<String, Integer> wanted = new TreeMap<>();
            o.lines().forEach(l -> wanted.merge(l.productId(), l.quantity(), Integer::sum));
            List<Map<String, Object>> shortages = new ArrayList<>();
            for (CatalogueRepository.Stock s : catalogue.lockStock(wanted.keySet())) {
                int requested = wanted.get(s.productId());
                if (s.available() < requested) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("sku", s.sku());
                    m.put("requested", requested);
                    m.put("available", s.available());
                    shortages.add(m);
                }
            }
            if (!shortages.isEmpty()) {
                throw new ErpProblem(409, "out-of-stock", "Insufficient stock for order " + orderId,
                        Map.of("shortages", shortages));
            }
            wanted.forEach(catalogue::addReserved);
            Reservation r = reservations.insert(orderId, wanted.entrySet().stream()
                    .map(e -> new Reservation.ReservedLine(e.getKey(), e.getValue())).toList());
            return new IdempotencyService.Response(201, r);
        });
    }

    /** ERPAPI-08 (pivot): needs a HELD reservation; emits {@code SalesOrderStatusChanged}. */
    public IdempotencyService.Response confirm(UUID key, String orderId) {
        return idempotency.execute(key, "POST /orders/" + orderId + "/confirmation", Map.of(), () -> {
            SalesOrder o = orders.lockById(orderId).orElseThrow(() -> notFound("Order", orderId));
            if (o.isConfirmedOrLater()) {
                return new IdempotencyService.Response(200, o);
            }
            if (!"CREATED".equals(o.status()) || o.reservation() == null || !"HELD".equals(o.reservation().status())) {
                throw invalidState("Order " + orderId + " needs a HELD reservation and status CREATED");
            }
            SalesOrder confirmed = orders.setStatus(orderId, "CONFIRMED");
            events.orderStatusChanged(confirmed);
            return new IdempotencyService.Response(200, confirmed);
        });
    }

    /** ERPAPI-09: idempotent by state; refused once confirmed. */
    public IdempotencyService.Response cancel(UUID key, String orderId, String reason) {
        return idempotency.execute(key, "POST /orders/" + orderId + "/cancellation", Map.of("reason", reason), () -> {
            SalesOrder o = orders.lockById(orderId).orElseThrow(() -> notFound("Order", orderId));
            if ("CANCELLED".equals(o.status())) {
                return new IdempotencyService.Response(200, o);
            }
            if (o.isConfirmedOrLater()) {
                throw invalidState("Order " + orderId + " is " + o.status() + " and cannot be cancelled");
            }
            SalesOrder cancelled = orders.setStatus(orderId, "CANCELLED");
            events.orderStatusChanged(cancelled);
            return new IdempotencyService.Response(200, cancelled);
        });
    }

    /** ERPAPI-10: idempotent by state; a consumed reservation cannot be released. */
    public IdempotencyService.Response release(UUID key, String reservationId) {
        return idempotency.execute(key, "POST /reservations/" + reservationId + "/release", Map.of(), () -> {
            Reservation r = reservations.lockById(reservationId)
                    .orElseThrow(() -> notFound("Reservation", reservationId));
            switch (r.status()) {
                case "RELEASED" -> {
                    return new IdempotencyService.Response(200, r);
                }
                case "CONSUMED" -> throw invalidState("Reservation " + reservationId + " was consumed by shipping");
                default -> {
                    catalogue.lockStock(r.lines().stream().map(Reservation.ReservedLine::productId).toList());
                    r.lines().forEach(l -> catalogue.addReserved(l.productId(), -l.quantity()));
                    reservations.setStatus(reservationId, "RELEASED");
                    return new IdempotencyService.Response(200,
                            new Reservation(r.reservationId(), r.orderId(), "RELEASED", r.lines()));
                }
            }
        });
    }

    /** ERPADM-04: fulfilment moves only forward from CONFIRMED; SHIPPED consumes the reservation. */
    @Transactional
    public SalesOrder fulfil(String orderId, String status) {
        SalesOrder o = orders.lockById(orderId).orElseThrow(() -> notFound("Order", orderId));
        int from = SalesOrder.FORWARD.indexOf(o.status());
        int to = SalesOrder.FORWARD.indexOf(status);
        if (from < 1 || to <= from || to < 2) {
            throw invalidState("Order " + orderId + " cannot move from " + o.status() + " to " + status);
        }
        if (to >= 3 && from < 3 && o.reservation() != null && "HELD".equals(o.reservation().status())) {
            catalogue.lockStock(o.reservation().lines().stream().map(Reservation.ReservedLine::productId).toList());
            o.reservation().lines().forEach(l -> catalogue.consume(l.productId(), l.quantity()));
            reservations.setStatus(o.reservation().reservationId(), "CONSUMED");
        }
        SalesOrder moved = orders.setStatus(orderId, status);
        events.orderStatusChanged(moved);
        return moved;
    }

    static ErpProblem notFound(String what, String id) {
        return new ErpProblem(404, "not-found", what + " " + id + " does not exist");
    }

    static ErpProblem invalidState(String detail) {
        return new ErpProblem(409, "invalid-state", Objects.requireNonNull(detail));
    }
}
