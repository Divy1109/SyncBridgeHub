package dev.syncbridge.mockerp.persistence;

import dev.syncbridge.mockerp.domain.Address;
import dev.syncbridge.mockerp.domain.OrderLine;
import dev.syncbridge.mockerp.domain.SalesOrder;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** ERP-05 and ERP-06. Lines are immutable after creation. */
@Repository
public class OrderRepository {

    private static final String COLS = """
            id, external_ref, customer_id, status, currency, total_minor, shipping_street, shipping_city,
            shipping_state, shipping_postal_code, shipping_country, version""";
    private final JdbcClient jdbc;
    private final ReservationRepository reservations;

    public OrderRepository(JdbcClient jdbc, ReservationRepository reservations) {
        this.jdbc = jdbc;
        this.reservations = reservations;
    }

    /** Inserts the order header unless the external reference exists; empty on conflict. */
    public Optional<String> insertHeader(String externalRef, String customerId, String currency, long totalMinor,
                                         Address a) {
        return jdbc.sql("""
                INSERT INTO erp.sales_order (id, external_ref, customer_id, currency, total_minor, shipping_street,
                       shipping_city, shipping_state, shipping_postal_code, shipping_country)
                VALUES ('SO-' || lpad(nextval('erp.order_seq')::text, 6, '0'), :ref, :cust, :cur, :total, :st, :ci,
                        :sa, :pc, :co)
                ON CONFLICT (external_ref) DO NOTHING
                RETURNING id""")
                .param("ref", externalRef).param("cust", customerId).param("cur", currency).param("total", totalMinor)
                .param("st", a.street()).param("ci", a.city()).param("sa", a.state()).param("pc", a.postalCode())
                .param("co", a.country())
                .query(String.class).optional();
    }

    public void insertLine(String orderId, OrderLine l) {
        jdbc.sql("""
                INSERT INTO erp.order_line (order_id, line_no, product_id, sku, quantity, unit_price_minor,
                       line_total_minor)
                VALUES (:o, :n, :p, :sku, :q, :u, :t)""")
                .param("o", orderId).param("n", l.lineNo()).param("p", l.productId()).param("sku", l.sku())
                .param("q", l.quantity()).param("u", l.unitPriceMinor()).param("t", l.lineTotalMinor()).update();
    }

    public Optional<SalesOrder> findById(String id) {
        return jdbc.sql("SELECT " + COLS + " FROM erp.sales_order WHERE id = :id").param("id", id)
                .query(this::header).optional().map(this::complete);
    }

    public Optional<SalesOrder> lockById(String id) {
        return jdbc.sql("SELECT " + COLS + " FROM erp.sales_order WHERE id = :id FOR UPDATE").param("id", id)
                .query(this::header).optional().map(this::complete);
    }

    public Optional<SalesOrder> findByExternalRef(String externalRef) {
        return jdbc.sql("SELECT " + COLS + " FROM erp.sales_order WHERE external_ref = :r").param("r", externalRef)
                .query(this::header).optional().map(this::complete);
    }

    public SalesOrder setStatus(String id, String status) {
        jdbc.sql("UPDATE erp.sales_order SET status = :s, version = version + 1, updated_at = now() WHERE id = :id")
                .param("s", status).param("id", id).update();
        return findById(id).orElseThrow();
    }

    private SalesOrder complete(SalesOrder header) {
        List<OrderLine> lines = jdbc.sql("""
                SELECT line_no, product_id, sku, quantity, unit_price_minor, line_total_minor
                  FROM erp.order_line WHERE order_id = :o ORDER BY line_no""")
                .param("o", header.id())
                .query((rs, n) -> new OrderLine(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                        rs.getLong(5), rs.getLong(6))).list();
        return new SalesOrder(header.id(), header.externalRef(), header.customerId(), header.status(),
                header.currency(), header.totalMinor(), header.shippingAddress(), header.version(), lines,
                reservations.findByOrder(header.id()).orElse(null));
    }

    private SalesOrder header(ResultSet rs, int n) throws SQLException {
        return new SalesOrder(rs.getString("id"), rs.getString("external_ref"), rs.getString("customer_id"),
                rs.getString("status"), rs.getString("currency"), rs.getLong("total_minor"),
                new Address(rs.getString("shipping_street"), rs.getString("shipping_city"),
                        rs.getString("shipping_state"), rs.getString("shipping_postal_code"),
                        rs.getString("shipping_country")),
                rs.getLong("version"), List.of(), null);
    }
}
