package dev.syncbridge.sync.application;

import dev.syncbridge.messaging.api.InboxClaim;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.platform.domain.OptimisticConflictException;
import dev.syncbridge.sync.domain.CanonicalAddress;
import dev.syncbridge.sync.domain.CustomerChange;
import dev.syncbridge.sync.domain.GroupChange;
import dev.syncbridge.sync.domain.GroupHash;
import dev.syncbridge.sync.domain.GroupState;
import dev.syncbridge.sync.domain.Side;
import dev.syncbridge.sync.domain.SideState;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.domain.SyncStatus;
import dev.syncbridge.sync.port.SyncRecordRepository;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Account changes from Salesforce (WF-02 steps 5–6 for {@code account}): stale check on the commit time (FR-10), echo
 * suppression (FR-05), delete as {@code SF_DELETED} (BR-09), and the Salesforce side of each changed group recorded
 * in the sync map. The shipping address goes through {@link AddressSync} (three-way resolution, MSG-07 to the ERP;
 * TS-005, UC-07); the name group is recorded only.
 */
@Component
public class AccountChangeHandler implements InboxHandler<CustomerChange> {

    static final String ENTITY = "account";
    private final SyncRecordRepository records;
    private final IdGenerator ids;
    private final EchoPolicy echo;
    private final AddressSync address;

    public AccountChangeHandler(SyncRecordRepository records, IdGenerator ids, EchoPolicy echo, AddressSync address) {
        this.records = records;
        this.ids = ids;
        this.echo = echo;
        this.address = address;
    }

    @Override
    public Class<CustomerChange> type() {
        return CustomerChange.class;
    }

    @Override
    public Outcome apply(InboxClaim claim, CustomerChange incoming) {
        SyncRecord existing = records.findBySfIdForUpdate(ENTITY, incoming.sfAccountId()).orElse(null);
        boolean partial = incoming.addressFields() != null && incoming.shippingAddress() != null
                && incoming.changedGroups().contains(AddressSync.GROUP);
        CanonicalAddress whole = partial ? wholeAddress(incoming, existing) : null;
        String partialNote = partial && whole == null ? AddressSync.GROUP + " not applied: the event carries only"
                + " the changed parts and the hub knows no earlier Salesforce value; request a resync (API-07)" : null;
        CustomerChange change = !partial ? incoming
                : whole == null ? incoming.withoutGroup(AddressSync.GROUP) : incoming.withWholeAddress(whole);
        Instant commitTs = change.sourceTimestamp();
        if (existing != null && existing.sfVersion() != null && commitTs != null
                && commitTs.isBefore(Instant.parse(existing.sfVersion()))) {
            return new Outcome(InboxStatus.STALE, "stale: commit " + commitTs + " < applied " + existing.sfVersion());
        }
        Map<String, String> hashes = groupHashes(change);
        if (existing != null && !hashes.isEmpty() && echo.isCandidate(change.commitUser(), change.changeOrigin())
                && hashes.entrySet().stream().allMatch(e -> {
                    SideState sf = existing.group(e.getKey()).sf();
                    return sf != null && sf.hash().equals(e.getValue());
                })) {
            return new Outcome(InboxStatus.ECHO, "echo of the hub's own write: " + String.join(", ", hashes.keySet()));
        }
        boolean created = existing == null;
        SyncRecord r = created ? SyncRecord.newFromSalesforce(ids.newId(), ENTITY, change.sfAccountId()) : existing;
        String ts = commitTs == null ? null : commitTs.toString();
        String addressNote = null;
        for (Map.Entry<String, String> e : hashes.entrySet()) {
            if (e.getKey().equals(AddressSync.GROUP) && !"DELETE".equals(change.changeType())) {
                CanonicalAddress a = java.util.Objects.requireNonNull(change.shippingAddress());
                AddressSync.Applied applied = address.apply(r, GroupChange.of(Side.SALESFORCE, a.toValues(),
                        commitTs, ts), claim.id(), claim.correlationId());
                r = applied.record();
                addressNote = AddressSync.GROUP + " " + applied.resolution().kind() + ": "
                        + applied.resolution().reason();
            } else {
                r = r.withGroup(e.getKey(), r.group(e.getKey()).withSf(new SideState(e.getValue(), ts, ts)));
            }
        }
        String note;
        switch (change.changeType()) {
            case "DELETE" -> {
                r = r.withStatus(SyncStatus.SF_DELETED);
                note = "Salesforce delete recorded as SF_DELETED; nothing deleted in the ERP (BR-09)";
            }
            case "UNDELETE" -> {
                r = r.withStatus(r.erpId() == null ? SyncStatus.PENDING_LINK : SyncStatus.ACTIVE);
                note = "undeleted in Salesforce";
            }
            default -> note = partialNote != null ? partialNote
                    : hashes.isEmpty() ? "no synchronised field group changed"
                    : addressNote != null ? addressNote
                    : "Salesforce side recorded: " + String.join(", ", hashes.keySet());
        }
        r = r.withSfVersion(ts == null ? r.sfVersion() : ts, claim.correlationId());
        boolean written = created ? records.insert(r) : records.update(r);
        if (!written) {
            throw new OptimisticConflictException("sync_record account " + change.sfAccountId());
        }
        return Outcome.processed(note);
    }

    /**
     * FC-47: an UPDATE carries only the address parts that changed. The others are taken from the Salesforce side
     * the hub last recorded, or from the agreed base while Salesforce still holds it. Without either, a part the
     * event left empty is unknown and the change is not applied ({@code null}); an event that carries every part
     * (as a fetch or snapshot does) needs neither.
     */
    static @Nullable CanonicalAddress wholeAddress(CustomerChange change, @Nullable SyncRecord existing) {
        Map<String, @Nullable String> event = java.util.Objects.requireNonNull(change.shippingAddress()).toValues();
        Set<String> carried = java.util.Objects.requireNonNull(change.addressFields());
        Map<String, @Nullable String> known = existing == null ? null : knownSalesforceAddress(existing);
        Map<String, @Nullable String> whole = new java.util.TreeMap<>();
        for (Map.Entry<String, @Nullable String> e : event.entrySet()) {
            if (carried.contains(e.getKey())) {
                whole.put(e.getKey(), e.getValue());
            } else if (known != null) {
                whole.put(e.getKey(), known.get(e.getKey()));
            } else if (e.getValue() != null) {
                whole.put(e.getKey(), e.getValue());
            } else {
                return null;
            }
        }
        return CanonicalAddress.fromValues(whole);
    }

    private static @Nullable Map<String, @Nullable String> knownSalesforceAddress(SyncRecord r) {
        GroupState g = r.group(AddressSync.GROUP);
        SideState sf = g.sf();
        if (sf != null && sf.values() != null) {
            return sf.values();
        }
        boolean salesforceHoldsBase = sf == null || sf.hash().equals(g.baseHash());
        return salesforceHoldsBase ? g.base() : null;
    }

    private static Map<String, String> groupHashes(CustomerChange c) {
        Map<String, String> m = new LinkedHashMap<>();
        if (c.changedGroups().contains(CustomerChange.GROUP_NAME)) {
            m.put(CustomerChange.GROUP_NAME, GroupHash.ofName(c.name()));
        }
        CanonicalAddress address = c.shippingAddress();
        if (c.changedGroups().contains(CustomerChange.GROUP_SHIPPING_ADDRESS) && address != null) {
            m.put(CustomerChange.GROUP_SHIPPING_ADDRESS, GroupHash.ofAddress(address));
        }
        return m;
    }
}
