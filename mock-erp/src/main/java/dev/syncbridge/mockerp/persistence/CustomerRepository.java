package dev.syncbridge.mockerp.persistence;

import dev.syncbridge.mockerp.domain.Address;
import dev.syncbridge.mockerp.domain.Customer;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** ERP-01. */
@Repository
public class CustomerRepository {

    private static final String COLS = """
            id, external_ref, name, shipping_street, shipping_city, shipping_state, shipping_postal_code,
            shipping_country, version""";
    private final JdbcClient jdbc;

    public CustomerRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Customer> findByExternalRef(String externalRef) {
        return jdbc.sql("SELECT " + COLS + " FROM erp.customer WHERE external_ref = :r").param("r", externalRef)
                .query(CustomerRepository::map).optional();
    }

    public Optional<Customer> findById(String id) {
        return jdbc.sql("SELECT " + COLS + " FROM erp.customer WHERE id = :id").param("id", id)
                .query(CustomerRepository::map).optional();
    }

    public Optional<Customer> lockById(String id) {
        return jdbc.sql("SELECT " + COLS + " FROM erp.customer WHERE id = :id FOR UPDATE").param("id", id)
                .query(CustomerRepository::map).optional();
    }

    /** Inserts unless the external reference exists; returns the new customer or empty on conflict. */
    public Optional<Customer> insert(String externalRef, String name, Address a) {
        return jdbc.sql("""
                INSERT INTO erp.customer (id, external_ref, name, shipping_street, shipping_city, shipping_state,
                       shipping_postal_code, shipping_country)
                VALUES ('C-' || lpad(nextval('erp.customer_seq')::text, 6, '0'), :r, :n, :st, :ci, :sa, :pc, :co)
                ON CONFLICT (external_ref) DO NOTHING
                RETURNING """ + " " + COLS)
                .param("r", externalRef).param("n", name).param("st", a.street()).param("ci", a.city())
                .param("sa", a.state()).param("pc", a.postalCode()).param("co", a.country())
                .query(CustomerRepository::map).optional();
    }

    public Customer updateAddress(String id, Address a) {
        return jdbc.sql("""
                UPDATE erp.customer SET shipping_street = :st, shipping_city = :ci, shipping_state = :sa,
                       shipping_postal_code = :pc, shipping_country = :co, version = version + 1, updated_at = now()
                 WHERE id = :id RETURNING """ + " " + COLS)
                .param("id", id).param("st", a.street()).param("ci", a.city()).param("sa", a.state())
                .param("pc", a.postalCode()).param("co", a.country()).query(CustomerRepository::map).single();
    }

    public List<Customer> modifiedSince(java.time.Instant since, String afterId, int limit) {
        return jdbc.sql("SELECT " + COLS + """
                 FROM erp.customer WHERE (updated_at, id) > (:since, :after) ORDER BY updated_at, id LIMIT :limit""")
                .param("since", java.sql.Timestamp.from(since)).param("after", afterId).param("limit", limit)
                .query(CustomerRepository::map).list();
    }

    static Customer map(ResultSet rs, int n) throws SQLException {
        return new Customer(rs.getString("id"), rs.getString("external_ref"), rs.getString("name"),
                new Address(rs.getString("shipping_street"), rs.getString("shipping_city"), rs.getString("shipping_state"),
                        rs.getString("shipping_postal_code"), rs.getString("shipping_country")),
                rs.getLong("version"));
    }
}
