package dev.syncbridge.salesforce.api;

import java.util.Map;

/** API-32 and API-01 {@code governor}: state, share, observed usage and lane buckets (ENT-09). */
public interface GovernorReads {

    Map<String, Object> governor();
}
