package dev.syncbridge.platform.api;

import java.time.Instant;

/**
 * The only source of time in application code (CR-09, ArchUnit rule 6). Leases, deadlines and ordering decisions
 * use {@code now()} inside SQL instead; {@link #databaseNow()} reads that clock when code needs the same value.
 */
public interface ClockPort {

    /** Application time (UTC); a controllable clock in tests. */
    Instant now();

    /** PostgreSQL {@code now()}: the clock leases and deadlines are compared against. */
    Instant databaseNow();
}
