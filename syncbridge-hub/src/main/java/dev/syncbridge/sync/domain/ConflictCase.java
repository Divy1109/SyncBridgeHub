package dev.syncbridge.sync.domain;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** ENT-07: a conflict the policy could not decide, or an order case, waiting for an operator (FR-13). */
public record ConflictCase(UUID id, Type type, UUID syncRecordId, String entity, @Nullable String fieldGroup,
                           @Nullable Map<String, @Nullable String> baseValues,
                           @Nullable Map<String, @Nullable String> sfValues,
                           @Nullable Map<String, @Nullable String> erpValues, @Nullable Instant sfSourceTs,
                           @Nullable Instant erpSourceTs, String strategyApplied, Status status,
                           @Nullable Choice resolution, @Nullable Map<String, @Nullable String> resolvedValues,
                           @Nullable String resolutionReason, @Nullable String resolvedBy, @Nullable Instant resolvedAt,
                           @Nullable Long triggerInboxEventId, UUID correlationId, long version) {

    public enum Type { FIELD_CONFLICT, ORDER_STATE_CONFLICT, ORDER_AMENDMENT_UNSUPPORTED }

    public enum Status { OPEN, RESOLVED, DISMISSED, SUPERSEDED }

    /** The operator's decision (API-23). */
    public enum Choice { TAKE_SALESFORCE, TAKE_ERP, CUSTOM, NO_ACTION }

    public ConflictCase {
        baseValues = copy(baseValues);
        sfValues = copy(sfValues);
        erpValues = copy(erpValues);
        resolvedValues = copy(resolvedValues);
    }

    /** A new open field conflict from the group's state after the resolver escalated (WF-10). */
    public static ConflictCase openField(UUID id, UUID syncRecordId, String entity, String group, GroupState state,
                                         Strategy escalatedBy, @Nullable Long triggerInboxEventId,
                                         UUID correlationId) {
        return new ConflictCase(id, Type.FIELD_CONFLICT, syncRecordId, entity, group, state.base(),
                values(state.sf()), values(state.erp()), ts(state.sf()), ts(state.erp()), escalatedBy.name(),
                Status.OPEN, null, null, null, null, null, triggerInboxEventId, correlationId, 0);
    }

    /** A new open order case (BR-05, BR-06): what Salesforce now says against the ERP order's status. */
    public static ConflictCase openOrder(UUID id, Type type, UUID syncRecordId, Map<String, @Nullable String> sfValues,
                                         @Nullable Map<String, @Nullable String> erpValues, @Nullable Instant sfTs,
                                         @Nullable Long triggerInboxEventId, UUID correlationId) {
        if (type == Type.FIELD_CONFLICT) {
            throw new IllegalArgumentException("not an order case");
        }
        return new ConflictCase(id, type, syncRecordId, "opportunity", null, null, sfValues, erpValues, sfTs, null,
                type == Type.ORDER_STATE_CONFLICT ? "BR-05" : "BR-06", Status.OPEN, null, null, null, null, null,
                triggerInboxEventId, correlationId, 0);
    }

    /** The same open order case with Salesforce's latest values. */
    public ConflictCase withLatestSalesforce(Map<String, @Nullable String> sf, @Nullable Instant sfTs,
                                             @Nullable Map<String, @Nullable String> erp,
                                             @Nullable Long triggerInboxEventId) {
        return new ConflictCase(id, type, syncRecordId, entity, fieldGroup, baseValues, sf, erp, sfTs, erpSourceTs,
                strategyApplied, status, resolution, resolvedValues, resolutionReason, resolvedBy, resolvedAt,
                triggerInboxEventId == null ? this.triggerInboxEventId : triggerInboxEventId, correlationId, version);
    }

    /** The same open case with each side's latest values (a newer conflicting change, docs/10 ENT-07). */
    public ConflictCase withLatest(GroupState state, @Nullable Long triggerInboxEventId) {
        return new ConflictCase(id, type, syncRecordId, entity, fieldGroup, state.base(), values(state.sf()),
                values(state.erp()), ts(state.sf()), ts(state.erp()), strategyApplied, status, resolution,
                resolvedValues, resolutionReason, resolvedBy, resolvedAt,
                triggerInboxEventId == null ? this.triggerInboxEventId : triggerInboxEventId, correlationId, version);
    }

    private static @Nullable Map<String, @Nullable String> values(@Nullable SideState s) {
        return s == null ? null : s.values();
    }

    private static @Nullable Instant ts(@Nullable SideState s) {
        return s == null || s.sourceTs() == null ? null : Instant.parse(s.sourceTs());
    }

    private static @Nullable Map<String, @Nullable String> copy(@Nullable Map<String, @Nullable String> m) {
        return m == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(m));
    }
}
