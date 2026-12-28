package dev.syncbridge.ingest.api;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Ops-api reads of listener checkpoints and backfill runs (ENT-02, ENT-04): API-01, 02, 04. */
public interface IngestReads {

    /** API-02 without the 24-hour counts: channel, state, base64 replay ID, timestamps, lag, leader epoch. */
    List<Map<String, Object>> channels();

    /** API-04. */
    Optional<Map<String, Object>> backfill(UUID id);
}
