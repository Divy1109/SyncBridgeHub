package dev.syncbridge.platform.adapter.persistence;

import dev.syncbridge.platform.api.LeaseGrant;
import dev.syncbridge.platform.port.LeaseRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcLeaseRepository implements LeaseRepository {

    // WF-15: take the lease if expired or already ours; the epoch (fencing token) changes only with the holder.
    private static final String ACQUIRE = """
            INSERT INTO platform.leader_lease AS l (lease_name, holder, epoch, acquired_at, renewed_at, expires_at)
            VALUES (:name, :holder, 1, now(), now(), now() + make_interval(secs => :ttl))
            ON CONFLICT (lease_name) DO UPDATE
               SET holder      = EXCLUDED.holder,
                   epoch       = CASE WHEN l.holder = EXCLUDED.holder THEN l.epoch ELSE l.epoch + 1 END,
                   acquired_at = CASE WHEN l.holder = EXCLUDED.holder THEN l.acquired_at ELSE now() END,
                   renewed_at  = now(),
                   expires_at  = EXCLUDED.expires_at
             WHERE l.expires_at < now() OR l.holder = EXCLUDED.holder
            RETURNING lease_name, holder, epoch, expires_at""";

    private final JdbcClient jdbc;

    JdbcLeaseRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<LeaseGrant> acquireOrRenew(String leaseName, String holder, Duration ttl) {
        return jdbc.sql(ACQUIRE).param("name", leaseName).param("holder", holder)
                .param("ttl", ttl.toMillis() / 1000.0).query(JdbcLeaseRepository::map).optional();
    }

    @Override
    public boolean release(String leaseName, String holder) {
        return jdbc.sql("""
                UPDATE platform.leader_lease SET expires_at = now() - interval '1 millisecond'
                 WHERE lease_name = :name AND holder = :holder AND expires_at >= now()""")
                .param("name", leaseName).param("holder", holder).update() == 1;
    }

    @Override
    public Optional<LeaseGrant> find(String leaseName) {
        return jdbc.sql("SELECT lease_name, holder, epoch, expires_at FROM platform.leader_lease WHERE lease_name = :name")
                .param("name", leaseName).query(JdbcLeaseRepository::map).optional();
    }

    private static LeaseGrant map(ResultSet rs, int row) throws SQLException {
        return new LeaseGrant(rs.getString("lease_name"), rs.getString("holder"), rs.getLong("epoch"),
                rs.getTimestamp("expires_at").toInstant());
    }
}
