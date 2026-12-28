package dev.syncbridge.sync.domain;

import java.time.Instant;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** An Opportunity CDC change, used for BR-05/BR-06 cases after Closed Won. */
public record OpportunityChange(String opportunityId, String changeType, @Nullable String stageName,
                                @Nullable String amount, Set<String> changedFields, @Nullable Instant sourceTimestamp,
                                @Nullable String commitUser, @Nullable String changeOrigin) {

    public static final String CLOSED_WON = "Closed Won";

    public OpportunityChange {
        changedFields = Set.copyOf(changedFields);
    }

    /** BR-06: the Amount roll-up moves with any line change, so it stands for both. */
    public boolean amountOrLinesChanged() {
        return changedFields.contains("Amount");
    }

    /** BR-05: the stage left Closed Won. */
    public boolean stageMovedFromWon() {
        return changedFields.contains("StageName") && !CLOSED_WON.equals(stageName);
    }
}
