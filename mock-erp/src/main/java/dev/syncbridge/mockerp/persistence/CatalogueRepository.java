package dev.syncbridge.mockerp.persistence;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** ERP-02 products, ERP-03 prices and ERP-04 stock. Stock rows are locked in product-ID order. */
@Repository
public class CatalogueRepository {

    public record Stock(String productId, String sku, int onHand, int reserved) {

        public int available() {
            return onHand - reserved;
        }
    }

    private final JdbcClient jdbc;

    public CatalogueRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Product ID → SKU for the given IDs that exist and are active. */
    public Map<String, String> activeSkus(Collection<String> productIds) {
        if (productIds.isEmpty()) {
            return Map.of();
        }
        return jdbc.sql("SELECT id, sku FROM erp.product WHERE id IN (:ids) AND active")
                .param("ids", List.copyOf(productIds))
                .query((rs, n) -> Map.entry(rs.getString(1), rs.getString(2))).list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    public record StockSnapshot(String productId, String sku, int onHand, int reserved, java.time.Instant updatedAt) {
    }

    public List<StockSnapshot> stock() {
        return jdbc.sql("""
                SELECT s.product_id, p.sku, s.on_hand, s.reserved, s.updated_at FROM erp.stock_item s
                  JOIN erp.product p ON p.id = s.product_id ORDER BY s.product_id""")
                .query(StockSnapshot.class).list();
    }

    public List<Stock> lockStock(Collection<String> productIds) {
        return jdbc.sql("""
                SELECT s.product_id, p.sku, s.on_hand, s.reserved FROM erp.stock_item s
                  JOIN erp.product p ON p.id = s.product_id
                 WHERE s.product_id IN (:ids) ORDER BY s.product_id FOR UPDATE OF s""")
                .param("ids", List.copyOf(productIds))
                .query((rs, n) -> new Stock(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getInt(4))).list();
    }

    public void addReserved(String productId, int delta) {
        jdbc.sql("""
                UPDATE erp.stock_item SET reserved = reserved + :d, version = version + 1, updated_at = now()
                 WHERE product_id = :p""").param("d", delta).param("p", productId).update();
    }

    /** Shipping consumes the reservation: stock leaves the warehouse. */
    public void consume(String productId, int quantity) {
        jdbc.sql("""
                UPDATE erp.stock_item SET on_hand = on_hand - :q, reserved = reserved - :q, version = version + 1,
                       updated_at = now() WHERE product_id = :p""").param("q", quantity).param("p", productId).update();
    }

    public Optional<Stock> setOnHand(String productId, int onHand) {
        return jdbc.sql("""
                UPDATE erp.stock_item s SET on_hand = :h, version = s.version + 1, updated_at = now()
                  FROM erp.product p WHERE p.id = s.product_id AND s.product_id = :p AND s.reserved <= :h
                RETURNING s.product_id, p.sku, s.on_hand, s.reserved""")
                .param("h", onHand).param("p", productId)
                .query((rs, n) -> new Stock(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getInt(4))).optional();
    }

    public boolean stockExists(String productId) {
        return jdbc.sql("SELECT count(*) FROM erp.stock_item WHERE product_id = :p").param("p", productId)
                .query(Long.class).single() > 0;
    }

    /** ERPADM-08: a price edit made outside any integration (version moves, no event). */
    /** ERPADM-09: name and/or active flag; the version moves. */
    public java.util.Optional<dev.syncbridge.mockerp.domain.Product> updateProduct(String id,
            @org.jspecify.annotations.Nullable String name, @org.jspecify.annotations.Nullable Boolean active) {
        return jdbc.sql("""
                UPDATE erp.product SET name = coalesce(:name, name), active = coalesce(:active, active),
                       version = version + 1, updated_at = now()
                 WHERE id = :id RETURNING id, sku, name, active, version""")
                .param("id", id).param("name", name).param("active", active)
                .query((rs, n) -> new dev.syncbridge.mockerp.domain.Product(rs.getString(1), rs.getString(2),
                        rs.getString(3), rs.getBoolean(4), rs.getLong(5))).optional();
    }

    /** ERPADM-10: a new list price; the version moves. */
    public java.util.Optional<dev.syncbridge.mockerp.domain.Price> setPrice(String productId, String currency,
                                                                          long listPriceMinor) {
        return jdbc.sql("""
                UPDATE erp.price SET list_price_minor = :v, version = version + 1, updated_at = now()
                 WHERE product_id = :p AND currency = :c
                RETURNING product_id, currency, list_price_minor, version""")
                .param("v", listPriceMinor).param("p", productId).param("c", currency)
                .query((rs, n) -> new dev.syncbridge.mockerp.domain.Price(rs.getString(1), rs.getString(2),
                        rs.getLong(3), rs.getLong(4))).optional();
    }

    public boolean silentPrice(String productId, String currency, long unitPriceMinor) {
        return jdbc.sql("""
                UPDATE erp.price SET list_price_minor = :v, version = version + 1, updated_at = now()
                 WHERE product_id = :p AND currency = :c""")
                .param("v", unitPriceMinor).param("p", productId).param("c", currency).update() == 1;
    }
}
