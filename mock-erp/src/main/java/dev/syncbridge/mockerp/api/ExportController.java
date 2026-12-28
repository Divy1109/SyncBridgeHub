package dev.syncbridge.mockerp.api;

import dev.syncbridge.mockerp.domain.ErpProblem;
import dev.syncbridge.mockerp.persistence.ExportRepository;
import dev.syncbridge.mockerp.persistence.ExportRepository.Kind;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** ERPAPI-11 to ERPAPI-16 (docs/12 §3.2): export pages for reconciliation and single product and price reads. */
@RestController
@RequestMapping("/erp/v1")
class ExportController {

    private final ExportRepository exports;

    ExportController(ExportRepository exports) {
        this.exports = exports;
    }

    @GetMapping(value = "/customers", params = "!externalRef")
    Map<String, Object> customers(@RequestParam(required = false) @Nullable Instant modifiedSince,
                                  @RequestParam(required = false) @Nullable String cursor,
                                  @RequestParam(defaultValue = "200") int limit) {
        return page(Kind.CUSTOMERS, modifiedSince, cursor, limit);
    }

    @GetMapping("/products")
    Map<String, Object> products(@RequestParam(required = false) @Nullable Instant modifiedSince,
                                 @RequestParam(required = false) @Nullable String cursor,
                                 @RequestParam(defaultValue = "200") int limit) {
        return page(Kind.PRODUCTS, modifiedSince, cursor, limit);
    }

    @GetMapping("/prices")
    Map<String, Object> prices(@RequestParam(required = false) @Nullable Instant modifiedSince,
                               @RequestParam(required = false) @Nullable String cursor,
                               @RequestParam(defaultValue = "200") int limit) {
        return page(Kind.PRICES, modifiedSince, cursor, limit);
    }

    @GetMapping(value = "/orders", params = "!externalRef")
    Map<String, Object> orders(@RequestParam(required = false) @Nullable Instant modifiedSince,
                               @RequestParam(required = false) @Nullable String cursor,
                               @RequestParam(defaultValue = "200") int limit) {
        return page(Kind.ORDERS, modifiedSince, cursor, limit);
    }

    @GetMapping("/products/{id}")
    Map<String, @Nullable Object> product(@PathVariable String id) {
        return exports.one(Kind.PRODUCTS, id).orElseThrow(() -> notFound("product " + id));
    }

    @GetMapping("/prices/{key}")
    Map<String, @Nullable Object> price(@PathVariable String key) {
        return exports.one(Kind.PRICES, key).orElseThrow(() -> notFound("price " + key));
    }

    private Map<String, Object> page(Kind kind, @Nullable Instant since, @Nullable String cursor, int limit) {
        if (limit < 1 || limit > 200) {
            throw new IllegalArgumentException("limit must be 1–200");
        }
        ExportRepository.Page p = exports.page(kind, since, cursor, limit);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", p.items());
        body.put("nextCursor", p.nextCursor());
        return body;
    }

    private static ErpProblem notFound(String what) {
        return new ErpProblem(404, "not-found", what + " not found");
    }
}
