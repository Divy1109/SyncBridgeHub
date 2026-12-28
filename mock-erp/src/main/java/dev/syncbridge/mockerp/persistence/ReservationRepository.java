package dev.syncbridge.mockerp.persistence;

import dev.syncbridge.mockerp.domain.Reservation;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** ERP-07. */
@Repository
public class ReservationRepository {

    private static final TypeReference<List<Reservation.ReservedLine>> LINES = new TypeReference<>() {
    };
    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ReservationRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public Reservation insert(String orderId, List<Reservation.ReservedLine> lines) {
        String id = jdbc.sql("""
                INSERT INTO erp.reservation (id, order_id, lines)
                VALUES ('R-' || lpad(nextval('erp.reservation_seq')::text, 6, '0'), :o, CAST(:lines AS jsonb))
                RETURNING id""")
                .param("o", orderId).param("lines", json.writeValueAsString(lines)).query(String.class).single();
        return new Reservation(id, orderId, "HELD", lines);
    }

    public Optional<Reservation> findByOrder(String orderId) {
        return find("order_id", orderId, false);
    }

    public Optional<Reservation> lockById(String id) {
        return find("id", id, true);
    }

    public void setStatus(String id, String status) {
        jdbc.sql("""
                UPDATE erp.reservation SET status = :s,
                       released_at = CASE WHEN :s = 'RELEASED' THEN now() ELSE released_at END
                 WHERE id = :id""").param("s", status).param("id", id).update();
    }

    private Optional<Reservation> find(String column, String value, boolean lock) {
        return jdbc.sql("SELECT id, order_id, status, lines::text FROM erp.reservation WHERE " + column + " = :v"
                        + (lock ? " FOR UPDATE" : ""))
                .param("v", value)
                .query((rs, n) -> new Reservation(rs.getString(1), rs.getString(2), rs.getString(3),
                        json.readValue(rs.getString(4), LINES)))
                .optional();
    }
}
