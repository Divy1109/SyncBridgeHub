package dev.syncbridge.platform.adapter.persistence;

import dev.syncbridge.platform.api.ClockPort;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** {@link ClockPort} backed by a {@link Clock} bean (system UTC; replaceable in tests) and the database clock. */
@Component
class JdbcClockPort implements ClockPort {

    private final Clock clock;
    private final JdbcClient jdbc;

    JdbcClockPort(Clock clock, JdbcClient jdbc) {
        this.clock = clock;
        this.jdbc = jdbc;
    }

    @Override
    public Instant now() {
        return clock.instant();
    }

    @Override
    public Instant databaseNow() {
        return jdbc.sql("SELECT now()").query(Timestamp.class).single().toInstant();
    }
}
