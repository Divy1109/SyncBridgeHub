package dev.syncbridge.salesforce.domain;

/** ENT-09 GLOBAL {@code state} (docs/13 §4.4): which lanes may take tokens. */
public enum GovernorState {
    NORMAL, LIVE_ONLY, WRITES_PAUSED, LIMIT_PAUSED;

    /** Whether {@code lane} may call Salesforce; an expired {@code LIMIT_PAUSED} lets LIVE probe first. */
    public boolean allows(Lane lane, boolean pauseExpired) {
        return switch (this) {
            case NORMAL -> true;
            case LIVE_ONLY -> lane == Lane.LIVE;
            case WRITES_PAUSED -> false;
            case LIMIT_PAUSED -> pauseExpired && lane == Lane.LIVE;
        };
    }
}
