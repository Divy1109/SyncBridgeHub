package dev.syncbridge.mockerp.persistence;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** ERP-08. */
@Repository
public class IdempotencyRepository {

    public record Stored(String endpoint, byte[] requestHash, int status, String bodyJson) {
    }

    private final JdbcClient jdbc;

    public IdempotencyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Serialises concurrent requests with the same key until the transaction ends. */
    public void lockKey(UUID key) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", key.toString()).query().singleRow();
    }

    public Optional<Stored> find(UUID key) {
        return jdbc.sql("""
                SELECT endpoint, request_hash, response_status, response_body::text AS body
                  FROM erp.idempotency_record WHERE idempotency_key = :k AND expires_at > now()""")
                .param("k", key)
                .query((rs, n) -> new Stored(rs.getString("endpoint"), rs.getBytes("request_hash"),
                        rs.getInt("response_status"), rs.getString("body"))).optional();
    }

    public void insert(UUID key, String endpoint, byte[] hash, int status, String bodyJson) {
        jdbc.sql("""
                INSERT INTO erp.idempotency_record (idempotency_key, endpoint, request_hash, response_status, response_body)
                VALUES (:k, :e, :h, :s, CAST(:b AS jsonb))
                ON CONFLICT (idempotency_key) DO UPDATE
                   SET endpoint = EXCLUDED.endpoint, request_hash = EXCLUDED.request_hash,
                       response_status = EXCLUDED.response_status, response_body = EXCLUDED.response_body,
                       created_at = now(), expires_at = now() + interval '30 days'
                 WHERE erp.idempotency_record.expires_at <= now()""")
                .param("k", key).param("e", endpoint).param("h", hash).param("s", status).param("b", bodyJson).update();
    }
}
