package dev.syncbridge.fixtures;

import dev.syncbridge.salesforce.domain.ApiUsage;
import dev.syncbridge.salesforce.domain.Lane;
import dev.syncbridge.salesforce.port.ApiGovernor;
import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;

/** A governor that grants every call and records what it saw, for client tests without a database. */
public class RecordingApiGovernor implements ApiGovernor {

    private final AtomicReference<@Nullable ApiUsage> latest = new AtomicReference<>();
    private final AtomicInteger acquired = new AtomicInteger();
    private final AtomicInteger limitErrors = new AtomicInteger();

    @Override
    public void acquire(Lane lane, int cost) {
        acquired.addAndGet(cost);
    }

    @Override
    public void acquireProbe() {
        acquired.incrementAndGet();
    }

    @Override
    public void observe(ApiUsage usage) {
        latest.set(usage);
    }

    @Override
    public void succeeded() {
    }

    @Override
    public void limitExceeded(String detail) {
        limitErrors.incrementAndGet();
    }

    @Override
    public Set<Lane> openLanes() {
        return EnumSet.allOf(Lane.class);
    }

    public @Nullable ApiUsage latest() {
        return latest.get();
    }

    public int acquired() {
        return acquired.get();
    }

    public int limitErrors() {
        return limitErrors.get();
    }
}
