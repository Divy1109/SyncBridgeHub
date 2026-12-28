package dev.syncbridge.sync.application;

import dev.syncbridge.messaging.api.AppendedMessage;
import dev.syncbridge.messaging.api.OutboxAppender;
import dev.syncbridge.messaging.api.OutboxMessage;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.sfwriter.api.SfWriteQueue;
import dev.syncbridge.sfwriter.api.SfWriteRequest;
import dev.syncbridge.sfwriter.api.WriteOrigin;
import dev.syncbridge.sfwriter.port.WriteLane;
import dev.syncbridge.sync.domain.CanonicalAddress;
import dev.syncbridge.sync.domain.ConflictResolver;
import dev.syncbridge.sync.domain.CustomerChange;
import dev.syncbridge.sync.domain.FieldPolicy;
import dev.syncbridge.sync.domain.GroupChange;
import dev.syncbridge.sync.domain.GroupState;
import dev.syncbridge.sync.domain.InFlightWrite;
import dev.syncbridge.sync.domain.PendingWrite;
import dev.syncbridge.sync.domain.Resolution;
import dev.syncbridge.sync.domain.Side;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.domain.ValidationException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The Account shipping address in both directions (T-5.2, UC-07/UC-08, FR-12): a change from either side goes
 * through {@link ConflictResolver} under the ENT-06 policy, and the write it decides is sent in the same transaction:
 * to the ERP as MSG-07 {@code UpsertCustomerAddress} with {@code If-Match} (ERPAPI-03), to Salesforce as a write
 * request on the Account. Callers hold the record's row lock (level 4) and persist the returned record.
 *
 * <p>Only one ERP command is in flight per record: its success moves the ERP version, so a second one sent meanwhile
 * would fail {@code If-Match} on the hub's own write. A newer value waits as the pending write and is sent when the
 * outcome arrives ({@link #sendToErpIfIdle}).
 */
public class AddressSync {

    public static final String ENTITY = "account";
    public static final String GROUP = CustomerChange.GROUP_SHIPPING_ADDRESS;
    static final String COMMAND = "UpsertCustomerAddress";

    /** The resolver's decision and the record it leaves (not yet persisted). */
    public record Applied(SyncRecord record, Resolution resolution) {
    }

    private final FieldPolicyService policies;
    private final FieldConflicts conflicts;
    private final OutboxAppender outbox;
    private final SfWriteQueue writes;
    private final JsonMapper json;
    private final ClockPort clock;

    public AddressSync(FieldPolicyService policies, FieldConflicts conflicts, OutboxAppender outbox,
                       SfWriteQueue writes, JsonMapper json, ClockPort clock) {
        this.clock = clock;
        this.policies = policies;
        this.conflicts = conflicts;
        this.outbox = outbox;
        this.writes = writes;
        this.json = json;
    }

    /**
     * Resolves one change of the group, opens, updates or supersedes its case (lock level 5), and sends the write the
     * resolution decided (levels 9 and 10).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Applied apply(SyncRecord r, GroupChange change, @Nullable Long triggerInboxEventId, UUID correlationId) {
        FieldPolicy policy = policy();
        Resolution res = ConflictResolver.resolve(policy, r.group(GROUP), change, conflicts.isOpen(r.id(), GROUP));
        conflicts.onResolution(r, GROUP, res, triggerInboxEventId, correlationId);
        GroupState next = res.state();
        PendingWrite write = res.write();
        if (write != null && write.target() == Side.SALESFORCE) {
            writeToSalesforce(r, write.values(), WriteOrigin.Kind.SYNC, syncRef(r), correlationId);
        }
        if (res.kind() == Resolution.Kind.CONFLICT && r.group(GROUP).pendingTo(Side.SALESFORCE) != null) {
            // FC-20: the losing value must not reach Salesforce; a request already claimed by a writer cannot be
            // withdrawn (the ERP side needs no withdrawal: If-Match refuses the in-flight command)
            writes.withdraw("Account", Objects.requireNonNull(r.sfId()), syncRef(r));
        }
        next = sendToErpIfIdle(r, next, correlationId);
        return new Applied(r.withGroup(GROUP, next), res);
    }

    private static String syncRef(SyncRecord r) {
        return "sync:" + r.id() + ":" + GROUP;
    }

    public FieldPolicy policy() {
        return policies.find(ENTITY, GROUP).orElseThrow(() -> ValidationException.of(ErrorCode.MAPPING_MISSING,
                GROUP, "no field policy for " + ENTITY + "." + GROUP));
    }

    /**
     * Sends the write pending to the ERP when the record is linked and no command is in flight; otherwise leaves it
     * pending (the in-flight command's outcome, or the link, sends it).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public GroupState sendToErpIfIdle(SyncRecord r, GroupState s, UUID correlationId) {
        PendingWrite p = s.pendingTo(Side.ERP);
        if (p == null || r.erpId() == null || r.erpVersion() == null || s.erpInFlight() != null) {
            return s;
        }
        CanonicalAddress a = CanonicalAddress.fromValues(p.values());
        if (!a.isDeliverable()) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, GROUP,
                    "the ERP needs street, city and an ISO alpha-2 country");
        }
        ObjectNode payload = json.createObjectNode();
        payload.put("erpCustomerId", r.erpId());
        ObjectNode address = payload.putObject("address");
        address.put("street", a.street());
        address.put("city", a.city());
        address.put("state", a.state());
        address.put("postalCode", a.postalCode());
        address.put("country", a.country());
        payload.put("expectedVersion", r.erpVersion());
        String sfId = Objects.requireNonNull(r.sfId(), "an Account record has a Salesforce ID");
        AppendedMessage m = outbox.append(OutboxMessage.command(COMMAND, "customer:" + sfId, "customer", sfId,
                payload.toString(), correlationId, "sync:" + r.id() + ":" + GROUP));
        return s.withErpInFlight(new InFlightWrite(m.commandId(), p.hash(), p.values(), r.erpVersion()));
    }

    /** Queues the Account write ({@code LIVE} lane); its success confirms the Salesforce side (TX-07). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void writeToSalesforce(SyncRecord r, Map<String, @Nullable String> values, WriteOrigin.Kind origin,
                                  String ref, UUID correlationId) {
        CanonicalAddress a = CanonicalAddress.fromValues(values);
        Map<String, @Nullable Object> fields = new LinkedHashMap<>();
        fields.put("ShippingStreet", a.street());
        fields.put("ShippingCity", a.city());
        fields.put("ShippingStateCode", a.state());
        fields.put("ShippingPostalCode", a.postalCode());
        fields.put("ShippingCountryCode", a.country());
        fields.put("SB_Sync_Status__c", "SYNCED"); // FC-45
        fields.put("SB_Last_Synced_At__c", clock.now().toString());
        writes.enqueue(new SfWriteRequest("Account", Objects.requireNonNull(r.sfId()), fields, WriteLane.LIVE,
                new WriteOrigin(origin, ref, false), correlationId));
    }

    /** The address in an ERP result map ({@code shippingAddress.<field>}, see {@code OutcomeClassifier}). */
    public static @Nullable CanonicalAddress fromResult(Map<String, String> result) {
        if (result.keySet().stream().noneMatch(k -> k.startsWith("shippingAddress."))) {
            return null;
        }
        return new CanonicalAddress(result.get("shippingAddress.street"), result.get("shippingAddress.city"),
                result.get("shippingAddress.state"), result.get("shippingAddress.postalCode"),
                result.get("shippingAddress.country"));
    }

    public static @Nullable Long version(Map<String, String> result) {
        String v = result.get("version");
        try {
            return v == null ? null : Long.valueOf(v);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
