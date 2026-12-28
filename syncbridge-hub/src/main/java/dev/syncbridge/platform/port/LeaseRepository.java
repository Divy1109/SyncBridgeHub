package dev.syncbridge.platform.port;

import dev.syncbridge.platform.api.LeaseGrant;
import java.time.Duration;
import java.util.Optional;

/** Persistence of ENT-03; each method is one autocommit statement (TX-11). */
public interface LeaseRepository {

    Optional<LeaseGrant> acquireOrRenew(String leaseName, String holder, Duration ttl);

    boolean release(String leaseName, String holder);

    Optional<LeaseGrant> find(String leaseName);
}
