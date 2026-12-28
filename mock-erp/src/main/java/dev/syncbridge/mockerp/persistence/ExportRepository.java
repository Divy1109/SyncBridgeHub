package dev.syncbridge.mockerp.persistence;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Export reads for reconciliation (ERPAPI-11 to ERPAPI-16): rows changed at or after {@code modifiedSince}, in
 * {@code (updated_at, key)} order, with an opaque cursor naming the last row returned.
 */
@Repository
public class ExportRepository {

    public enum Kind { CUSTOMERS, PRODUCTS, PRICES, ORDERS }

    public record Page(List<Map<String, @Nullable Object>> items, @Nullable String nextCursor) {
    }

    private record Source(String select, String key) {
    }

    private static final Map<Kind, Source> SOURCES = Map.of(
            Kind.CUSTOMERS, new Source("""
                    SELECT id AS k, id, external_ref, name, shipping_street, shipping_city, shipping_state,
                           shipping_postal_code, shipping_country, version, updated_at FROM erp.customer""", "id"),
            Kind.PRODUCTS, new Source("""
                    SELECT id AS k, id, sku, name, active, version, updated_at FROM erp.product""", "id"),
            Kind.PRICES, new Source("""
                    SELECT product_id || ':' || currency AS k, product_id, currency, list_price_minor, version,
                           updated_at FROM erp.price""", "product_id || ':' || currency"),
            Kind.ORDERS, new Source("""
                    SELECT o.id AS k, o.id, o.external_ref, o.customer_id, o.status, o.currency, o.total_minor,
                           o.version, o.updated_at, r.id AS reservation_id, r.status AS reservation_status
                      FROM erp.sales_order o LEFT JOIN erp.reservation r ON r.order_id = o.id""", "o.id"));

    private final JdbcClient jdbc;

    public ExportRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Page page(Kind kind, @Nullable Instant since, @Nullable String cursor, int limit) {
        Source s = SOURCES.get(kind);
        String alias = kind == Kind.ORDERS ? "o." : "";
        Instant afterTs = Instant.EPOCH;
        String afterKey = "";
        if (cursor != null) {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|", 2);
            if (parts.length != 2) {
                throw new IllegalArgumentException("bad cursor");
            }
            afterTs = Instant.parse(parts[0]);
            afterKey = parts[1];
        }
        List<Map<String, @Nullable Object>> rows = jdbc.sql("SELECT * FROM (" + s.select() + " WHERE " + alias
                        + "updated_at >= :since) x WHERE (x.updated_at, x.k) > (:afterTs, :afterKey)"
                        + " ORDER BY x.updated_at, x.k LIMIT :n")
                .param("since", Timestamp.from(since == null ? Instant.EPOCH : since))
                .param("afterTs", Timestamp.from(afterTs)).param("afterKey", afterKey).param("n", limit + 1)
                .query((rs, i) -> item(kind, rs)).list();
        String next = null;
        if (rows.size() > limit) {
            rows = new ArrayList<>(rows.subList(0, limit));
            Map<String, @Nullable Object> last = rows.getLast();
            next = Base64.getUrlEncoder().withoutPadding().encodeToString((last.get("updatedAt") + "|"
                    + last.get("_key")).getBytes(StandardCharsets.UTF_8));
        }
        rows.forEach(r -> r.remove("_key"));
        return new Page(rows, next);
    }

    public Optional<Map<String, @Nullable Object>> one(Kind kind, String key) {
        Source s = SOURCES.get(kind);
        return jdbc.sql("SELECT * FROM (" + s.select() + ") x WHERE x.k = :key").param("key", key)
                .query((rs, i) -> item(kind, rs)).optional().map(m -> {
                    m.remove("_key");
                    return m;
                });
    }

    private static Map<String, @Nullable Object> item(Kind kind, ResultSet rs) throws SQLException {
        Map<String, @Nullable Object> m = new LinkedHashMap<>();
        switch (kind) {
            case CUSTOMERS -> {
                m.put("id", rs.getString("id"));
                m.put("externalRef", rs.getString("external_ref"));
                m.put("name", rs.getString("name"));
                Map<String, @Nullable Object> a = new LinkedHashMap<>();
                a.put("street", rs.getString("shipping_street"));
                a.put("city", rs.getString("shipping_city"));
                a.put("state", rs.getString("shipping_state"));
                a.put("postalCode", rs.getString("shipping_postal_code"));
                a.put("country", rs.getString("shipping_country"));
                m.put("shippingAddress", a);
            }
            case PRODUCTS -> {
                m.put("id", rs.getString("id"));
                m.put("sku", rs.getString("sku"));
                m.put("name", rs.getString("name"));
                m.put("active", rs.getBoolean("active"));
            }
            case PRICES -> {
                m.put("productId", rs.getString("product_id"));
                m.put("currency", rs.getString("currency"));
                m.put("listPriceMinor", rs.getLong("list_price_minor"));
            }
            case ORDERS -> {
                m.put("id", rs.getString("id"));
                m.put("externalRef", rs.getString("external_ref"));
                m.put("customerId", rs.getString("customer_id"));
                m.put("status", rs.getString("status"));
                m.put("currency", rs.getString("currency"));
                m.put("totalMinor", rs.getLong("total_minor"));
                String reservation = rs.getString("reservation_id");
                if (reservation != null) {
                    m.put("reservation", Map.of("id", reservation, "status", rs.getString("reservation_status")));
                }
            }
        }
        m.put("version", rs.getLong("version"));
        m.put("updatedAt", rs.getTimestamp("updated_at").toInstant().toString());
        m.put("_key", rs.getString("k"));
        return m;
    }
}
