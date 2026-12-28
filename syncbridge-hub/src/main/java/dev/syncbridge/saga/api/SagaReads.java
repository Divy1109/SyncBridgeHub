package dev.syncbridge.saga.api;

import dev.syncbridge.platform.api.Page;
import dev.syncbridge.platform.api.PageRequest;
import dev.syncbridge.platform.api.TimelineEntry;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Ops-api reads of order sagas (ENT-10, 11): API-01, 11, 12, 33, 36. */
public interface SagaReads {

    /** API-11 filters; {@code stuck}: deadline passed or NEEDS_ATTENTION. */
    record SagaFilter(@Nullable String status, @Nullable Boolean stuck, @Nullable String businessKey,
                      @Nullable UUID correlationId, @Nullable Instant from, @Nullable Instant to) {
    }

    Page sagas(SagaFilter filter, PageRequest page);

    /** API-12: the saga with its context and step log. */
    Optional<Map<String, Object>> saga(UUID id);

    /** API-01 {@code sagas}: running, stuck and needsAttention. */
    Map<String, Object> counts();

    /** Sagas and their steps by business key or correlation ID (API-33, API-36). */
    List<TimelineEntry> timeline(Collection<String> businessKeys, Collection<UUID> correlationIds, int limit);
}
