package dev.syncbridge.platform.adapter.persistence;

import dev.syncbridge.platform.port.OpsCommandRepository;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcOpsCommandRepository implements OpsCommandRepository {

    private final JdbcClient jdbc;

    JdbcOpsCommandRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insertOrRenewExpired(String principal, UUID key, String endpoint, byte[] requestHash) {
        return jdbc.sql("""
                INSERT INTO platform.ops_command (principal, idempotency_key, endpoint, request_hash)
                VALUES (:principal, :key, :endpoint, :hash)
                ON CONFLICT (principal, idempotency_key) DO UPDATE
                   SET endpoint = EXCLUDED.endpoint, request_hash = EXCLUDED.request_hash, status = 'IN_PROGRESS',
                       response_status = NULL, response_body = NULL, created_at = now(), completed_at = NULL,
                       expires_at = now() + interval '24 hours'
                 WHERE platform.ops_command.expires_at < now()
                    OR (platform.ops_command.status = 'IN_PROGRESS'
                        AND platform.ops_command.created_at < now() - interval '10 minutes')
                RETURNING true""")
                .param("principal", principal).param("key", key).param("endpoint", endpoint).param("hash", requestHash)
                .query(Boolean.class).optional().isPresent();
    }

    @Override
    public Optional<Stored> find(String principal, UUID key) {
        return jdbc.sql("""
                SELECT endpoint, request_hash, status, response_status, response_body::text AS body
                  FROM platform.ops_command WHERE principal = :principal AND idempotency_key = :key""")
                .param("principal", principal).param("key", key)
                .query((rs, n) -> new Stored(rs.getString("endpoint"), rs.getBytes("request_hash"),
                        rs.getString("status"), (Integer) rs.getObject("response_status"), rs.getString("body")))
                .optional();
    }

    @Override
    public void complete(String principal, UUID key, int status, String body) {
        jdbc.sql("""
                UPDATE platform.ops_command
                   SET status = 'COMPLETED', response_status = :status, response_body = CAST(:body AS jsonb),
                       completed_at = now()
                 WHERE principal = :principal AND idempotency_key = :key AND status = 'IN_PROGRESS'""")
                .param("principal", principal).param("key", key).param("status", status).param("body", body).update();
    }

    @Override
    public int deleteExpired() {
        return jdbc.sql("DELETE FROM platform.ops_command WHERE expires_at < now()").update();
    }

    @Override
    public void deleteInProgress(String principal, UUID key) {
        jdbc.sql("""
                DELETE FROM platform.ops_command
                 WHERE principal = :principal AND idempotency_key = :key AND status = 'IN_PROGRESS'""")
                .param("principal", principal).param("key", key).update();
    }
}
