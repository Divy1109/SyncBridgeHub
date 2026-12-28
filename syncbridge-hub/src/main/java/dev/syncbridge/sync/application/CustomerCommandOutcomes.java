package dev.syncbridge.sync.application;

import dev.syncbridge.erp.api.CommandOutcome;
import dev.syncbridge.erp.api.ErpCommandType;
import dev.syncbridge.erp.port.CommandOutcomeListener;
import dev.syncbridge.erp.port.CommandOutcomeObserver;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.OptimisticConflictException;
import dev.syncbridge.sync.domain.CanonicalAddress;
import dev.syncbridge.sync.domain.GroupChange;
import dev.syncbridge.sync.domain.GroupHash;
import dev.syncbridge.sync.domain.GroupState;
import dev.syncbridge.sync.domain.InFlightWrite;
import dev.syncbridge.sync.domain.Side;
import dev.syncbridge.sync.domain.SideState;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.domain.SyncStatus;
import dev.syncbridge.sync.port.SyncRecordRepository;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * ERP command outcomes the sync map needs (TX-05):
 * <ul>
 *   <li>MSG-07 {@code UpsertCustomerAddress}, which the sync module owns: success confirms the ERP side and sends any
 *       newer pending value; {@code VERSION_MISMATCH} (412) runs conflict detection on the ERP's current address from
 *       the 412 body (docs/12 §3, the re-read) and resends with the current version if the hub's value still stands.
 *   <li>{@code EnsureCustomer}, which the saga owns: observed to link the Account to the ERP customer and seed the
 *       address base with what the ERP holds.
 * </ul>
 */
public class CustomerCommandOutcomes implements CommandOutcomeListener, CommandOutcomeObserver {

    private static final Logger log = LoggerFactory.getLogger(CustomerCommandOutcomes.class);

    private final SyncRecordRepository records;
    private final AddressSync address;
    private final IdGenerator ids;

    public CustomerCommandOutcomes(SyncRecordRepository records, AddressSync address, IdGenerator ids) {
        this.records = records;
        this.address = address;
        this.ids = ids;
    }

    @Override
    public Set<ErpCommandType> handles() {
        return Set.of(ErpCommandType.UPSERT_CUSTOMER_ADDRESS);
    }

    @Override
    public Set<ErpCommandType> observes() {
        return Set.of(ErpCommandType.ENSURE_CUSTOMER);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean onOutcome(CommandOutcome o) {
        if (o.status() == CommandOutcome.Status.FAILED_RETRYABLE) {
            return false;
        }
        SyncRecord r = records.findBySfIdForUpdate(AddressSync.ENTITY, o.aggregateId()).orElse(null);
        GroupState g = r == null ? null : r.group(AddressSync.GROUP);
        InFlightWrite f = g == null ? null : g.erpInFlight();
        if (r == null || f == null || !f.commandId().equals(o.commandId())) {
            return false; // a duplicate or late outcome: the record has moved on
        }
        UUID corr = o.correlationId() == null ? r.id() : o.correlationId();
        Long version = AddressSync.version(o.result());
        switch (o.status()) {
            case SUCCEEDED -> {
                r = r.withErpVersion(version);
                g = g.withErpInFlight(null)
                        .withSide(Side.ERP, new SideState(f.hash(), null, version == null ? null : version.toString(),
                                f.values()))
                        .confirm(Side.ERP, f.hash());
                save(r.withGroup(AddressSync.GROUP, address.sendToErpIfIdle(r, g, corr)));
            }
            case BUSINESS_REJECTED -> {
                r = r.withErpVersion(version).withGroup(AddressSync.GROUP, g.withErpInFlight(null));
                if (o.code() == ErrorCode.ERP_VERSION_MISMATCH) {
                    CanonicalAddress current = AddressSync.fromResult(o.result());
                    if (current != null) {
                        r = address.apply(r, GroupChange.of(Side.ERP, current.toValues(), null,
                                version == null ? null : version.toString()), null, corr).record();
                    } else {
                        r = r.withGroup(AddressSync.GROUP,
                                address.sendToErpIfIdle(r, r.group(AddressSync.GROUP), corr));
                    }
                } else {
                    log.warn("ERP rejected address command {} with {}: the pending ERP write is withdrawn",
                            o.commandId(), o.code());
                    r = r.withGroup(AddressSync.GROUP, r.group(AddressSync.GROUP).withoutPendingTo(Side.ERP));
                }
                save(r);
            }
            case FAILED_PERMANENT -> {
                // dead-lettered: the command stays in flight so a DLQ replay (same command ID) can still complete it
                log.warn("address command {} failed permanently ({}); it waits in the DLQ", o.commandId(), o.code());
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    /**
     * {@code EnsureCustomer} succeeded: links the Account to the ERP customer, records the ERP's address and makes it
     * the base if none is known yet, then sends an address change Salesforce made before the link.
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void observe(CommandOutcome o) {
        if (o.status() != CommandOutcome.Status.SUCCEEDED) {
            return;
        }
        String sfId = o.result().get("externalRef");
        String customerId = o.result().get("customerId");
        if (sfId == null || customerId == null) {
            log.warn("EnsureCustomer {} succeeded without externalRef or customerId; Account not linked",
                    o.commandId());
            return;
        }
        Long version = AddressSync.version(o.result());
        SyncRecord existing = records.findBySfIdForUpdate(AddressSync.ENTITY, sfId).orElse(null);
        if (existing != null && existing.erpId() != null && !existing.erpId().equals(customerId)) {
            log.warn("Account {} is linked to {}, not {}; link left unchanged", sfId, existing.erpId(), customerId);
            return;
        }
        if (existing != null && customerId.equals(existing.erpId()) && version != null
                && existing.erpVersion() != null && existing.erpVersion() >= version) {
            return; // already linked at this version (a repeat of the outcome)
        }
        SyncRecord r = (existing == null ? SyncRecord.newFromSalesforce(ids.newId(), AddressSync.ENTITY, sfId)
                : existing).withErp(customerId, version);
        if (r.status() == SyncStatus.PENDING_LINK) {
            r = r.withStatus(SyncStatus.ACTIVE);
        }
        CanonicalAddress a = AddressSync.fromResult(o.result());
        if (a != null) {
            String hash = GroupHash.ofAddress(a);
            GroupState g = r.group(AddressSync.GROUP)
                    .withSide(Side.ERP, new SideState(hash, null, version == null ? null : version.toString(),
                            a.toValues()));
            if (g.baseHash() == null) {
                g = g.withBase(hash, a.toValues());
            }
            g = g.confirm(Side.ERP, hash);
            UUID corr = o.correlationId() == null ? r.id() : o.correlationId();
            r = r.withGroup(AddressSync.GROUP, address.sendToErpIfIdle(r, g, corr));
        }
        if (existing == null ? !records.insert(r) : !records.update(r)) {
            throw new OptimisticConflictException("sync_record account " + sfId);
        }
    }

    private void save(@Nullable SyncRecord r) {
        if (r != null && !records.update(r)) {
            throw new OptimisticConflictException("sync_record " + r.id());
        }
    }
}
