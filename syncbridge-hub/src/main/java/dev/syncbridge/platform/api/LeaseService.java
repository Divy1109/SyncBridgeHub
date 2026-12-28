package dev.syncbridge.platform.api;

import java.time.Duration;
import java.util.Optional;

/**
 * Leader leases for singleton roles (WF-15, CR-01). Every call is one autocommit statement (TX-11); never called
 * inside a business transaction (docs/13 §2.2).
 */
public interface LeaseService {

    /**
     * Acquires the lease if it is free or expired, or renews it if this instance already holds it. The epoch increases
     * only when the holder changes. Idempotent for the current holder.
     *
     * @return the grant, or empty when another live instance holds the lease (standby)
     */
    Optional<LeaseGrant> tryAcquire(String leaseName, Duration ttl);

    /** Gives the lease up at once (graceful shutdown); returns false if this instance did not hold it. */
    boolean release(String leaseName);

    /** Current holder row, if any, for status views. */
    Optional<LeaseGrant> current(String leaseName);
}
