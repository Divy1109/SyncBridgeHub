package dev.syncbridge.messaging.api;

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

/** Ops-api reads of messaging state (ENT-01, 12, 13, 14, 20): API-01, 02, 05, 06, 08, 15, 16, 33, 36. */
public interface MessagingReads {

    /** An inbox key: entity and its ID in the source system. */
    record EntityKey(String entity, String entityId) {
    }

    /** An inbox event's ID and correlation ID. */
    record QueuedEvent(long id, @Nullable UUID correlationId) {
    }

    /** API-08 filters. */
    record InboxFilter(@Nullable String status, @Nullable String source, @Nullable String entity,
                       @Nullable String entityId, @Nullable UUID correlationId, @Nullable Instant from,
                       @Nullable Instant to) {
    }

    /** API-15 filters; {@code queue} is {@code commands} or {@code events}. */
    record DlqFilter(@Nullable String queue, @Nullable String status, @Nullable String messageType,
                     @Nullable Instant from, @Nullable Instant to) {
    }

    /** API-08, newest first; the payload only when asked. */
    Page inboxEvents(InboxFilter filter, PageRequest page, boolean withPayload);

    /** API-01 backlog counters (inbox and outbox). */
    Map<String, Object> backlog();

    long openDlqMessages();

    /** API-02: events received per channel since {@code since}. */
    Map<String, Long> eventsPerChannelSince(Instant since);

    /** API-15. */
    Page dlqMessages(DlqFilter filter, PageRequest page);

    /** API-16: the message with {@code body}, {@code attributes} and {@code failures}. */
    Optional<Map<String, Object>> dlqMessage(UUID id);

    /** One inbox event as API-08 lists it (API-09/10 responses). */
    Optional<Map<String, Object>> inboxEvent(long id);

    /** The ID of an inbox event by its source and event ID. */
    Optional<Long> inboxEventId(String source, String eventId);

    /** The oldest quarantined event of a key, which blocks it (API-07 {@code blockedBy}). */
    Optional<Long> firstQuarantined(EntityKey key);

    /**
     * The API-07 resync of a key still waiting for its fetch ({@code HUB_COMMAND}/{@code RESYNC}, {@code NEEDS_FETCH},
     * not claimed by the gap fetcher), the oldest if several (FC-53).
     */
    Optional<QueuedEvent> waitingResync(EntityKey key);

    /** API-06: the last {@code limit} inbox events of the keys, newest first. */
    List<Map<String, Object>> recentInboxEvents(Collection<EntityKey> keys, int limit);

    /** API-05/06: quarantined (blocking) inbox events per key. */
    Map<EntityKey, Long> quarantinedPerKey(Collection<EntityKey> keys);

    /** API-05 {@code correlationId} filter: the keys of inbox events with this correlation ID. */
    List<EntityKey> keysWithCorrelation(UUID correlationId);

    /** Inbox events and blocked duplicates of the keys (API-36). */
    List<TimelineEntry> timelineForKeys(Collection<EntityKey> keys, int limit);

    /** Inbox events, published messages, failures and DLQ messages of the correlation IDs (API-33, API-36). */
    List<TimelineEntry> timelineForCorrelations(Collection<UUID> correlationIds, int limit);
}
