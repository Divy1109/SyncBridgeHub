package dev.syncbridge.mockerp.service;

import dev.syncbridge.mockerp.persistence.ErpOutboxRepository;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Appends an ERP event (MSG-10–13) to ERP-09 in the transaction of the change (the ERP's own outbox). Envelope as
 * docs/12 §4.2 with {@code eventId}; the payload carries {@code causedBy.commandId} when a hub command caused it.
 */
@Service
public class ErpEvents {

    private final ErpOutboxRepository outbox;
    private final JsonMapper json;

    public ErpEvents(ErpOutboxRepository outbox, JsonMapper json) {
        this.outbox = outbox;
        this.json = json;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID emit(String type, String groupId, String aggregateType, String aggregateId,
                     Map<String, Object> payload) {
        RequestContext.Values ctx = RequestContext.current();
        UUID eventId = UUID.randomUUID();
        String now = Instant.now().toString();
        Map<String, Object> body = new LinkedHashMap<>(payload);
        body.put("occurredAt", now);
        body.put("causedBy", ctx.commandId() == null ? null : Map.of("commandId", ctx.commandId().toString(),
                "origin", "SYNCBRIDGE"));
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("messageId", eventId.toString());
        envelope.put("eventId", eventId.toString());
        envelope.put("type", type);
        envelope.put("schemaVersion", 1);
        envelope.put("occurredAt", now);
        envelope.put("correlationId", ctx.correlationId().toString());
        envelope.put("aggregate", Map.of("type", aggregateType, "id", aggregateId));
        envelope.put("payload", body);
        outbox.insert(eventId, type, groupId, json.writeValueAsString(envelope));
        return eventId;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void orderStatusChanged(dev.syncbridge.mockerp.domain.SalesOrder o) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("orderId", o.id());
        p.put("externalRef", o.externalRef());
        p.put("status", o.status());
        p.put("version", o.version());
        emit("SalesOrderStatusChanged", "sales-order:" + o.id(), "sales_order", o.id(), p);
    }

    /** MSG-12 (docs/12 §4.3). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void productUpserted(dev.syncbridge.mockerp.domain.Product pr) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("productId", pr.id());
        p.put("sku", pr.sku());
        p.put("name", pr.name());
        p.put("active", pr.active());
        p.put("version", pr.version());
        emit("ProductUpserted", "product:" + pr.id(), "product", pr.id(), p);
    }

    /** MSG-13 (docs/12 §4.3). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void priceChanged(dev.syncbridge.mockerp.domain.Price pr) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("productId", pr.productId());
        p.put("currency", pr.currency());
        p.put("listPriceMinor", pr.listPriceMinor());
        p.put("version", pr.version());
        String key = pr.productId() + ":" + pr.currency();
        emit("PriceChanged", "price:" + key, "price", key, p);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void customerAddressChanged(dev.syncbridge.mockerp.domain.Customer c) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("customerId", c.id());
        p.put("externalRef", c.externalRef());
        p.put("address", c.shippingAddress());
        p.put("version", c.version());
        emit("CustomerAddressChanged", "customer:" + c.id(), "customer", c.id(), p);
    }
}
