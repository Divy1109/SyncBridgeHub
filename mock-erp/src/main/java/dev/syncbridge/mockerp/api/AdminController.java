package dev.syncbridge.mockerp.api;

import dev.syncbridge.mockerp.domain.Address;
import dev.syncbridge.mockerp.domain.Customer;
import dev.syncbridge.mockerp.domain.ErpProblem;
import dev.syncbridge.mockerp.domain.SalesOrder;
import dev.syncbridge.mockerp.persistence.CatalogueRepository;
import dev.syncbridge.mockerp.persistence.OrderRepository;
import dev.syncbridge.mockerp.service.CustomerService;
import dev.syncbridge.mockerp.service.OrderService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Demo and test endpoints ERPADM-04 to 10 (docs/12 §3.2); reachable only inside the VPC / Compose network. */
@RestController
@RequestMapping("/erp/admin")
class AdminController {

    record FulfilmentBody(@NotBlank String status) {
    }

    record AddressEditBody(@NotNull @Valid CustomerController.AddressBody shippingAddress) {
    }

    record StockBody(@PositiveOrZero int onHand) {
    }

    record SilentEditBody(@NotBlank String field, @NotNull JsonNode value) {
    }

    record ProductEditBody(@jakarta.validation.constraints.Size(min = 1, max = 255) String name, Boolean active) {
    }

    record PriceBody(@PositiveOrZero long listPriceMinor) {
    }

    record RedeliverBody(@jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(5) int copies,
                         Boolean outOfOrder) {

        boolean afterNewer() {
            return Boolean.TRUE.equals(outOfOrder);
        }
    }

    private final OrderService orders;
    private final CustomerService customers;
    private final CatalogueRepository catalogue;
    private final OrderRepository orderRepository;
    private final JsonMapper json;
    private final dev.syncbridge.mockerp.service.ErpEvents events;
    private final dev.syncbridge.mockerp.persistence.ErpOutboxRepository outbox;

    AdminController(OrderService orders, CustomerService customers, CatalogueRepository catalogue,
                    OrderRepository orderRepository, JsonMapper json, dev.syncbridge.mockerp.service.ErpEvents events,
                    dev.syncbridge.mockerp.persistence.ErpOutboxRepository outbox) {
        this.events = events;
        this.outbox = outbox;
        this.orders = orders;
        this.customers = customers;
        this.catalogue = catalogue;
        this.orderRepository = orderRepository;
        this.json = json;
    }

    @org.springframework.web.bind.annotation.GetMapping("/stock")
    Map<String, Object> stock() {
        return Map.of("items", catalogue.stock());
    }

    @org.springframework.web.bind.annotation.GetMapping("/events")
    Map<String, Object> recent(@org.springframework.web.bind.annotation.RequestParam(defaultValue = "50") int limit) {
        if (limit < 1 || limit > 100) {
            throw new ErpProblem(400, "validation-failed", "limit must be between 1 and 100");
        }
        return Map.of("items", outbox.recent(limit));
    }

    @PostMapping("/orders/{id}/fulfilment")
    SalesOrder fulfil(@PathVariable String id, @Valid @RequestBody FulfilmentBody b) {
        return orders.fulfil(id, b.status());
    }

    @PatchMapping("/customers/{id}")
    Customer editAddress(@PathVariable String id, @Valid @RequestBody AddressEditBody b) {
        return customers.adminEditAddress(id, address(b.shippingAddress()));
    }

    @PutMapping("/stock/{productId}")
    @Transactional
    CatalogueRepository.Stock stock(@PathVariable String productId, @Valid @RequestBody StockBody b) {
        if (!catalogue.stockExists(productId)) {
            throw new ErpProblem(404, "not-found", "Product " + productId + " has no stock row");
        }
        return catalogue.setOnHand(productId, b.onHand()).orElseThrow(() -> new ErpProblem(409, "invalid-state",
                "On hand " + b.onHand() + " is below the reserved quantity of " + productId));
    }

    /** ERPADM-09: an ERP user edits a product (emits {@code ProductUpserted}, UC-06). */
    @PatchMapping("/products/{id}")
    @Transactional
    dev.syncbridge.mockerp.domain.Product editProduct(@PathVariable String id, @Valid @RequestBody ProductEditBody b) {
        var p = catalogue.updateProduct(id, b.name(), b.active())
                .orElseThrow(() -> new ErpProblem(404, "not-found", "Product " + id));
        events.productUpserted(p);
        return p;
    }

    /** ERPADM-10: an ERP user changes a list price, key {@code <productId>:<currency>} (emits {@code PriceChanged}). */
    @PutMapping("/prices/{key}")
    @Transactional
    dev.syncbridge.mockerp.domain.Price editPrice(@PathVariable String key, @Valid @RequestBody PriceBody b) {
        String[] k = key.split(":");
        var p = (k.length == 2 ? catalogue.setPrice(k[0], k[1], b.listPriceMinor())
                : java.util.Optional.<dev.syncbridge.mockerp.domain.Price>empty())
                .orElseThrow(() -> new ErpProblem(404, "not-found", "Price " + key + " (use <productId>:<currency>)"));
        events.priceChanged(p);
        return p;
    }

    /** ERPADM-06: queue an event again as copies, optionally after a newer event of its group (UC-16). */
    @PostMapping("/events/{id}/redeliver")
    @Transactional
    ResponseEntity<Map<String, Object>> redeliver(@PathVariable java.util.UUID id,
                                                  @Valid @RequestBody RedeliverBody b) {
        return switch (outbox.redeliver(id, b.copies(), b.afterNewer())) {
            case QUEUED -> ResponseEntity.accepted().body(Map.of("eventId", id, "copies", b.copies()));
            case NOT_FOUND -> throw new ErpProblem(404, "not-found", "Event " + id);
            case NOTHING_TO_OVERTAKE -> throw new ErpProblem(409, "invalid-state",
                    "Event " + id + " is the newest of its group; outOfOrder needs a newer one");
        };
    }

    /** ERPADM-08: changes made outside any integration; the row version moves, no event, no outbox row. */
    @PatchMapping("/silent/{entity}/{id}")
    @Transactional
    Object silent(@PathVariable String entity, @PathVariable String id, @Valid @RequestBody SilentEditBody b) {
        return switch (entity + "." + b.field()) {
            case "customer.shippingAddress" -> customers.silentEditAddress(id,
                    address(json.treeToValue(b.value(), CustomerController.AddressBody.class)));
            case "order.status" -> {
                orderRepository.lockById(id).orElseThrow(() -> new ErpProblem(404, "not-found", "Order " + id));
                yield orderRepository.setStatus(id, b.value().asString());
            }
            case "price.unitPriceMinor" -> {
                String[] key = id.split(":");
                if (key.length != 2 || !catalogue.silentPrice(key[0], key[1], b.value().asLong())) {
                    throw new ErpProblem(404, "not-found", "Price " + id + " (use <productId>:<currency>)");
                }
                yield Map.of("id", id, "unitPriceMinor", b.value().asLong());
            }
            default -> throw new ErpProblem(400, "validation-failed", "Unsupported silent edit " + entity + "."
                    + b.field());
        };
    }

    private static Address address(CustomerController.AddressBody a) {
        return new Address(a.street(), a.city(), a.state(), a.postalCode(), a.country());
    }
}
