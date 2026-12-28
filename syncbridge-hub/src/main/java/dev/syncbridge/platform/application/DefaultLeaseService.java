package dev.syncbridge.platform.application;

import dev.syncbridge.platform.api.InstanceId;
import dev.syncbridge.platform.api.LeaseGrant;
import dev.syncbridge.platform.api.LeaseService;
import dev.syncbridge.platform.port.LeaseRepository;
import java.time.Duration;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** WF-15. Deliberately not {@code @Transactional}: each call is its own autocommit statement (TX-11). */
@Service
class DefaultLeaseService implements LeaseService {

    private final LeaseRepository leases;
    private final InstanceId instanceId;

    DefaultLeaseService(LeaseRepository leases, InstanceId instanceId) {
        this.leases = leases;
        this.instanceId = instanceId;
    }

    @Override
    public Optional<LeaseGrant> tryAcquire(String leaseName, Duration ttl) {
        return leases.acquireOrRenew(leaseName, instanceId.value(), ttl);
    }

    @Override
    public boolean release(String leaseName) {
        return leases.release(leaseName, instanceId.value());
    }

    @Override
    public Optional<LeaseGrant> current(String leaseName) {
        return leases.find(leaseName);
    }
}
