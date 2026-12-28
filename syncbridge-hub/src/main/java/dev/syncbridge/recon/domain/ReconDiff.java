package dev.syncbridge.recon.domain;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * ENT-16: one difference a run found. {@code details} holds both sides' values (masked for viewers by the API) and
 * hashes; {@code autoRepairable} is true only for groups with an ERP source of truth and for a missing saga (FR-30).
 */
public record ReconDiff(UUID id, UUID runId, String entity, @Nullable String sfId, @Nullable String erpId,
                        DiffType type, @Nullable String fieldGroup, Map<String, @Nullable Object> details,
                        RepairAction repairAction, boolean autoRepairable, Status status,
                        @Nullable String repairRef, @Nullable Instant actionedAt) {

    public enum Status {
        OPEN, REPAIR_QUEUED, REPAIR_APPLIED, REPAIRED, REPAIR_FAILED, DISMISSED, AUTO_RESOLVED
    }

    public ReconDiff {
        details = Collections.unmodifiableMap(new LinkedHashMap<>(details));
    }

    public static ReconDiff open(UUID id, UUID runId, String entity, @Nullable String sfId, @Nullable String erpId,
                                 DiffType type, @Nullable String fieldGroup, Map<String, @Nullable Object> details,
                                 RepairAction action, boolean autoRepairable) {
        return new ReconDiff(id, runId, entity, sfId, erpId, type, fieldGroup, details, action, autoRepairable,
                Status.OPEN, null, null);
    }

    /** The record the diff is about ({@code record_key}): the ERP ID, or the Salesforce ID when the ERP has none. */
    public String recordKey() {
        return erpId != null ? erpId : Objects.requireNonNull(sfId, "sfId");
    }
}
