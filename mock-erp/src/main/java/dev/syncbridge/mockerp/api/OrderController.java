package dev.syncbridge.mockerp.api;

import dev.syncbridge.mockerp.domain.Address;
import dev.syncbridge.mockerp.domain.SalesOrder;
import dev.syncbridge.mockerp.service.IdempotencyService;
import dev.syncbridge.mockerp.service.OrderService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** ERPAPI-04–10 (docs/12 §3.2). */
@RestController
@RequestMapping("/erp/v1")
class OrderController {

    record LineBody(@Min(1) int lineNo, @NotBlank String productId, @NotBlank String sku, @Min(1) @Max(1_000_000) int quantity,
                    @PositiveOrZero long unitPriceMinor) {
    }

    record CreateOrderBody(@NotBlank @Size(min = 15, max = 18) String externalRef, @NotBlank String customerId,
                           @NotBlank @Pattern(regexp = "[A-Z]{3}") String currency,
                           @NotNull @Valid CustomerController.AddressBody shippingAddress,
                           @NotEmpty @Size(max = 200) List<@Valid LineBody> lines) {
    }

    record CancelBody(@Nullable @Size(max = 500) String reason) {
    }

    private final OrderService orders;

    OrderController(OrderService orders) {
        this.orders = orders;
    }

    @PostMapping("/orders")
    ResponseEntity<Object> create(@RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody CreateOrderBody b) {
        CustomerController.AddressBody a = b.shippingAddress();
        return answer(orders.create(key, new OrderService.CreateOrder(b.externalRef(), b.customerId(), b.currency(),
                new Address(a.street(), a.city(), a.state(), a.postalCode(), a.country()),
                b.lines().stream().map(l -> new OrderService.Line(l.lineNo(), l.productId(), l.sku(), l.quantity(),
                        l.unitPriceMinor())).toList())));
    }

    @GetMapping("/orders/{id}")
    ResponseEntity<SalesOrder> get(@PathVariable String id) {
        SalesOrder o = orders.get(id);
        return ResponseEntity.ok().eTag("\"" + o.version() + "\"").body(o);
    }

    @GetMapping(value = "/orders", params = "externalRef")
    Map<String, Object> byExternalRef(@RequestParam String externalRef) {
        return Map.of("items", orders.findByExternalRef(externalRef));
    }

    @PostMapping("/orders/{id}/reservations")
    ResponseEntity<Object> reserve(@PathVariable String id, @RequestHeader("Idempotency-Key") UUID key) {
        return answer(orders.reserve(key, id));
    }

    @PostMapping("/orders/{id}/confirmation")
    ResponseEntity<Object> confirm(@PathVariable String id, @RequestHeader("Idempotency-Key") UUID key) {
        return answer(orders.confirm(key, id));
    }

    @PostMapping("/orders/{id}/cancellation")
    ResponseEntity<Object> cancel(@PathVariable String id, @RequestHeader("Idempotency-Key") UUID key,
                                  @Valid @RequestBody(required = false) @Nullable CancelBody body) {
        String reason = body == null || body.reason() == null ? "" : body.reason();
        return answer(orders.cancel(key, id, reason));
    }

    @PostMapping("/reservations/{id}/release")
    ResponseEntity<Object> release(@PathVariable String id, @RequestHeader("Idempotency-Key") UUID key) {
        return answer(orders.release(key, id));
    }

    static ResponseEntity<Object> answer(IdempotencyService.Response r) {
        return ResponseEntity.status(r.status()).body(r.body());
    }
}
