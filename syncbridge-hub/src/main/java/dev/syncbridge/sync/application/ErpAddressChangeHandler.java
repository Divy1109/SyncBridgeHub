package dev.syncbridge.sync.application;

import dev.syncbridge.messaging.api.InboxClaim;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.platform.domain.OptimisticConflictException;
import dev.syncbridge.sync.domain.ErpAddressChange;
import dev.syncbridge.sync.domain.GroupChange;
import dev.syncbridge.sync.domain.GroupState;
import dev.syncbridge.sync.domain.InFlightWrite;
import dev.syncbridge.sync.domain.Resolution;
import dev.syncbridge.sync.domain.Side;
import dev.syncbridge.sync.domain.SideState;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.domain.SyncStatus;
import dev.syncbridge.sync.port.SyncRecordRepository;
import org.springframework.stereotype.Component;

/**
 * MSG-11 {@code CustomerAddressChanged} (UC-08, TS-006): the ERP's address goes through {@link AddressSync} and, when
 * it wins, is written to the Account. The event caused by the hub's own in-flight command confirms it ({@code ECHO});
 * an event older than the version the hub already holds is {@code STALE}.
 */
@Component
public class ErpAddressChangeHandler implements InboxHandler<ErpAddressChange> {

    private final SyncRecordRepository records;
    private final AddressSync address;

    public ErpAddressChangeHandler(SyncRecordRepository records, AddressSync address) {
        this.records = records;
        this.address = address;
    }

    @Override
    public Class<ErpAddressChange> type() {
        return ErpAddressChange.class;
    }

    @Override
    public Outcome apply(InboxClaim claim, ErpAddressChange c) {
        SyncRecord r = records.findByErpIdForUpdate(AddressSync.ENTITY, c.customerId()).orElse(null);
        if (r == null && c.externalRef() != null) {
            // the ERP knows the Account (externalRef) before the hub has stored the link
            r = records.findBySfIdForUpdate(AddressSync.ENTITY, c.externalRef())
                    .filter(x -> x.erpId() == null).orElse(null);
            if (r != null) {
                r = r.withErp(c.customerId(), null);
                r = r.status() == SyncStatus.PENDING_LINK ? r.withStatus(SyncStatus.ACTIVE) : r;
            }
        }
        if (r == null) {
            return new Outcome(InboxStatus.SKIPPED, "no synced Account is linked to ERP customer " + c.customerId());
        }
        if (r.erpVersion() != null && c.version() < r.erpVersion()) {
            return new Outcome(InboxStatus.STALE, "stale: ERP version " + c.version() + " < " + r.erpVersion());
        }
        GroupChange change = GroupChange.of(Side.ERP, c.address().toValues(), c.occurredAt(),
                Long.toString(c.version()));
        GroupState g = r.group(AddressSync.GROUP);
        InFlightWrite inFlight = g.erpInFlight();
        if (c.causedByCommandId() != null && inFlight != null && inFlight.commandId().equals(c.causedByCommandId())) {
            // the hub's own command landed; its outcome (still to come) sends any newer pending value
            g = g.withSide(Side.ERP, SideState.of(change)).confirm(Side.ERP, change.hash());
            save(r.withErpVersion(c.version()).withGroup(AddressSync.GROUP, g));
            return new Outcome(InboxStatus.ECHO, "the ERP applied the hub's command " + inFlight.commandId());
        }
        r = r.withErpVersion(c.version());
        if (r.status() == SyncStatus.SF_DELETED) {
            save(r.withGroup(AddressSync.GROUP, g.withSide(Side.ERP, SideState.of(change))));
            return Outcome.processed("Account is deleted in Salesforce (BR-09): ERP side recorded only");
        }
        AddressSync.Applied applied = address.apply(r, change, claim.id(), claim.correlationId());
        save(applied.record());
        Resolution res = applied.resolution();
        String note = AddressSync.GROUP + " " + res.kind() + ": " + res.reason();
        boolean own = res.kind() == Resolution.Kind.CONFIRMED
                || res.kind() == Resolution.Kind.NO_CHANGE && c.causedByCommandId() != null;
        return own ? new Outcome(InboxStatus.ECHO, note) : Outcome.processed(note);
    }

    private void save(SyncRecord r) {
        if (!records.update(r)) {
            throw new OptimisticConflictException("sync_record " + r.id());
        }
    }
}
