package dev.syncbridge.sync.application;

import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.sync.domain.ConflictCase;
import dev.syncbridge.sync.domain.Resolution;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.port.ConflictCaseRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The {@code conflict_case} side of WF-10 inside TX-03: an escalated resolution opens the group's case, or updates the
 * open one with each side's latest values; agreement supersedes it. Counter {@code syncbridge.conflicts.opened
 * {entity,group}} and gauge {@code syncbridge.conflicts.open} (docs/16 §3.2).
 */
public class FieldConflicts {

    private final ConflictCaseRepository cases;
    private final IdGenerator ids;
    private final ClockPort clock;
    private final MeterRegistry meters;
    private final AtomicLong open = new AtomicLong();

    public FieldConflicts(ConflictCaseRepository cases, IdGenerator ids, ClockPort clock, MeterRegistry meters) {
        this.cases = cases;
        this.ids = ids;
        this.clock = clock;
        this.meters = meters;
        meters.gauge("syncbridge.conflicts.open", open);
    }

    /** Whether a field case is open for this record and group; locks it (level 5, after the sync record). */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean isOpen(UUID syncRecordId, String group) {
        return cases.findOpenForUpdate(syncRecordId, ConflictCase.Type.FIELD_CONFLICT, group).isPresent();
    }

    /**
     * Records what {@code r} means for the group's case; returns the open case after the change, if any.
     *
     * @param record the sync record as it will be stored (its group state already {@code r.state()})
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ConflictCase> onResolution(SyncRecord record, String group, Resolution r,
                                               @Nullable Long triggerInboxEventId, UUID correlationId) {
        Optional<ConflictCase> current = cases.findOpenForUpdate(record.id(), ConflictCase.Type.FIELD_CONFLICT, group);
        Optional<ConflictCase> result = current;
        if (r.opensOrUpdatesCase()) {
            if (current.isPresent()) {
                ConflictCase updated = current.get().withLatest(r.state(), triggerInboxEventId);
                require(cases.updateValues(updated), updated.id());
                result = Optional.of(updated);
            } else {
                ConflictCase c = ConflictCase.openField(ids.newId(), record.id(), record.entity(), group, r.state(),
                        java.util.Objects.requireNonNull(r.escalatedBy()), triggerInboxEventId, correlationId);
                // the record's row lock (level 4) serialises writers of one record, so the insert cannot race
                require(cases.insert(c), c.id());
                meters.counter("syncbridge.conflicts.opened", "entity", record.entity(), "group", group).increment();
                result = Optional.of(c);
            }
        } else if (r.supersedesCase() && current.isPresent()) {
            ConflictCase c = current.get();
            require(cases.close(c.id(), c.version(), ConflictCase.Status.SUPERSEDED, null, null, null, "system",
                    clock.now()), c.id());
            result = Optional.empty();
        }
        if (r.opensOrUpdatesCase() || r.supersedesCase()) {
            open.set(cases.countOpen());
        }
        return result;
    }

    /**
     * Opens the record's order case of {@code type}, or brings the open one up to date (one open case per record and
     * type, {@code ux_conflict_open}); BR-05, BR-06. Returns the case.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ConflictCase openOrder(SyncRecord record, ConflictCase.Type type, Map<String, @Nullable String> sfValues,
                                  @Nullable Map<String, @Nullable String> erpValues, java.time.@Nullable Instant sfTs,
                                  @Nullable Long triggerInboxEventId, UUID correlationId) {
        Optional<ConflictCase> current = cases.findOpenForUpdate(record.id(), type, null);
        if (current.isPresent()) {
            ConflictCase updated = current.get().withLatestSalesforce(sfValues, sfTs, erpValues, triggerInboxEventId);
            require(cases.updateValues(updated), updated.id());
            return updated;
        }
        ConflictCase c = ConflictCase.openOrder(ids.newId(), type, record.id(), sfValues, erpValues, sfTs,
                triggerInboxEventId, correlationId);
        require(cases.insert(c), c.id());
        meters.counter("syncbridge.conflicts.opened", "entity", record.entity(), "group", type.name()).increment();
        open.set(cases.countOpen());
        return c;
    }

    /** Re-reads the open-case gauge after a case was closed elsewhere (an operator's resolution). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void refreshOpen() {
        open.set(cases.countOpen());
    }

    private static void require(boolean written, UUID id) {
        if (!written) {
            throw new dev.syncbridge.platform.domain.OptimisticConflictException("conflict_case " + id);
        }
    }
}
