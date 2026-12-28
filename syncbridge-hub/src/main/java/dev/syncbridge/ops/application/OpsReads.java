package dev.syncbridge.ops.application;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import dev.syncbridge.ingest.api.IngestReads;
import dev.syncbridge.messaging.api.MessagingReads;
import dev.syncbridge.messaging.api.MessagingReads.EntityKey;
import dev.syncbridge.messaging.api.QueueDepths;
import dev.syncbridge.platform.api.ApiProblemException;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.api.Page;
import dev.syncbridge.platform.api.PageRequest;
import dev.syncbridge.platform.api.PlatformReads;
import dev.syncbridge.platform.api.TimelineEntry;
import dev.syncbridge.recon.api.ReconReads;
import dev.syncbridge.saga.api.SagaReads;
import dev.syncbridge.salesforce.api.GovernorReads;
import dev.syncbridge.sfwriter.api.SfWriteReads;
import dev.syncbridge.sync.api.SyncReads;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The ops-api reads (T-6.3) composed from each module's read interface; no module's tables are read here
 * (ADR-0018). Masking is applied by the controllers with {@link Masking}.
 */
public class OpsReads {

    /** API-33 and API-36 cap. */
    public static final int MAX_ENTRIES = 500;

    private final PlatformReads platform;
    private final MessagingReads messaging;
    private final QueueDepths queues;
    private final IngestReads ingest;
    private final SyncReads sync;
    private final SagaReads sagas;
    private final SfWriteReads writes;
    private final ReconReads recon;
    private final GovernorReads governor;
    private final FlowControl flows;
    private final Map<String, Object> settings;
    private final Clock clock;
    private final @Nullable Cache<String, Map<String, Object>> statusCache;

    public OpsReads(PlatformReads platform, MessagingReads messaging, QueueDepths queues, IngestReads ingest,
                    SyncReads sync, SagaReads sagas, SfWriteReads writes, ReconReads recon, GovernorReads governor,
                    FlowControl flows, Clock clock, Duration statusCache, Map<String, Object> settings) {
        this.settings = Map.copyOf(settings);
        this.platform = platform;
        this.messaging = messaging;
        this.queues = queues;
        this.ingest = ingest;
        this.sync = sync;
        this.sagas = sagas;
        this.writes = writes;
        this.recon = recon;
        this.governor = governor;
        this.flows = flows;
        this.clock = clock;
        this.statusCache = statusCache.isZero() ? null
                : Caffeine.newBuilder().expireAfterWrite(statusCache).<String, Map<String, Object>>build();
    }

    /** API-01, cached per process. */
    public Map<String, Object> status() {
        return statusCache == null ? computeStatus() : statusCache.get("status", k -> computeStatus());
    }

    private Map<String, Object> computeStatus() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generatedAt", clock.instant());
        out.put("settings", settings);
        Map<String, Object> listener = new LinkedHashMap<>();
        listener.put("leader", platform.leaseHolder("listener"));
        listener.put("channels", ingest.channels().stream().map(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("channel", c.get("channel"));
            m.put("state", c.get("subscriptionState"));
            m.put("lagSeconds", c.get("lagSeconds"));
            m.put("lastEventAt", c.get("lastReceivedAt"));
            return m;
        }).toList());
        out.put("listener", listener);
        Map<String, Object> backlogs = new LinkedHashMap<>(messaging.backlog());
        backlogs.putAll(writes.backlog());
        QueueDepths.Depths depths = queues.visible();
        backlogs.put("erpCommandsVisible", depths.erpCommandsVisible());
        backlogs.put("erpEventsVisible", depths.erpEventsVisible());
        out.put("backlogs", backlogs);
        out.put("dlq", Map.of("open", messaging.openDlqMessages()));
        out.put("conflicts", Map.of("open", sync.openConflicts()));
        out.put("sagas", sagas.counts());
        out.put("erpCircuit", platform.erpCircuits());
        Map<String, Object> g = governor.governor();
        Map<String, Object> gov = new LinkedHashMap<>();
        gov.put("state", g.get("state"));
        gov.put("sharePercent", g.get("sharePercent"));
        if (g.get("observed") instanceof Map<?, ?> o) {
            gov.put("observedUsed", o.get("used"));
            gov.put("observedMax", o.get("max"));
        }
        out.put("governor", gov);
        out.put("flows", flows.all().stream()
                .map(f -> Map.of("flowId", f.flow().id(), "state", f.running() ? "RUNNING" : "PAUSED")).toList());
        out.put("lastReconciliation", recon.lastRun().orElse(null));
        return out;
    }

    /** API-02. */
    public List<Map<String, Object>> channels() {
        Map<String, Long> counts = messaging.eventsPerChannelSince(clock.instant().minus(Duration.ofHours(24)));
        return ingest.channels().stream().map(c -> {
            Map<String, Object> m = new LinkedHashMap<>(c);
            m.put("eventsLast24h", counts.getOrDefault((String) c.get("channel"), 0L));
            return m;
        }).toList();
    }

    public Map<String, Object> backfill(UUID id) {
        return found(ingest.backfill(id).orElse(null), "Backfill run " + id);
    }

    /** API-05: the sync filter, with the correlation ID also matched through inbox events. */
    public Page records(SyncReads.RecordFilter filter, PageRequest page) {
        SyncReads.RecordFilter f = filter;
        if (filter.correlationId() != null) {
            List<String> ids = messaging.keysWithCorrelation(filter.correlationId()).stream()
                    .map(EntityKey::entityId).toList();
            f = new SyncReads.RecordFilter(filter.entity(), filter.sfId(), filter.erpId(), filter.correlationId(), ids,
                    filter.status(), filter.hasOpenConflict());
        }
        Page p = sync.records(f, page);
        Map<EntityKey, Long> blocked = messaging.quarantinedPerKey(
                p.items().stream().flatMap(r -> keys(r).stream()).toList());
        List<Map<String, Object>> items = p.items().stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.remove("updatedAt");
            m.remove("correlationId");
            m.put("blockedInboxEvents", keys(r).stream().mapToLong(k -> blocked.getOrDefault(k, 0L)).sum());
            return m;
        }).toList();
        return new Page(items, p.nextCursor());
    }

    /** API-06. */
    public Map<String, Object> record(UUID id) {
        Map<String, Object> r = new LinkedHashMap<>(found(sync.record(id).orElse(null), "Sync record " + id));
        List<EntityKey> keys = keys(r);
        Object sfId = r.get("sfId");
        r.put("pendingWrites", sfId == null ? List.of() : writes.pendingWrites((String) sfId));
        r.put("recentInboxEvents", messaging.recentInboxEvents(keys, 10));
        r.put("blockedInboxEvents", messaging.quarantinedPerKey(keys).values().stream().mapToLong(Long::longValue).sum());
        return r;
    }

    /** API-36: the record's life across both systems, oldest first. */
    public Map<String, Object> timeline(UUID id, @Nullable Instant from, @Nullable Instant to,
                                        @Nullable Set<String> kinds, int limit) {
        if (limit < 1 || limit > MAX_ENTRIES) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_ENTRIES);
        }
        Map<String, Object> r = found(sync.record(id).orElse(null), "Sync record " + id);
        String entity = (String) r.get("entity");
        String sfId = (String) r.get("sfId");
        String erpId = (String) r.get("erpId");
        List<String> ids = new ArrayList<>();
        if (sfId != null) {
            ids.add(sfId);
        }
        if (erpId != null) {
            ids.add(erpId);
        }
        int fetch = MAX_ENTRIES + 1;
        List<TimelineEntry> entries = new ArrayList<>(messaging.timelineForKeys(keys(r), fetch));
        Set<UUID> correlations = new LinkedHashSet<>();
        entries.forEach(e -> addCorrelation(correlations, e.correlationId()));
        addCorrelation(correlations, (String) r.get("correlationId"));
        List<TimelineEntry> sagaEntries = sagas.timeline(sfId == null ? List.of() : List.of(sfId), List.of(), fetch);
        sagaEntries.forEach(e -> addCorrelation(correlations, e.correlationId()));
        entries.addAll(sagaEntries);
        entries.addAll(messaging.timelineForCorrelations(correlations, fetch));
        entries.addAll(writes.timeline(sfId == null ? List.of() : List.of(sfId), correlations, fetch));
        entries.addAll(sync.timeline(List.of(id), List.of(), fetch));
        entries.addAll(recon.timeline(entity, ids, fetch));
        List<String> targets = new ArrayList<>(ids);
        targets.add(id.toString());
        entries.addAll(platform.auditTimeline(targets, List.of(), fetch));

        List<TimelineEntry> all = distinct(entries);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("attempts", all.stream().filter(e -> e.kind().equals("SAGA_STEP") || e.kind().equals("SF_WRITE"))
                .count());
        summary.put("duplicatesBlocked", all.stream().filter(e -> e.kind().equals("DUPLICATE_BLOCKED")).count());
        summary.put("conflicts", all.stream().filter(e -> e.kind().equals("CONFLICT")).count());
        summary.put("repairs", all.stream().filter(e -> e.kind().equals("RECON_DIFF")).count());
        summary.put("correlationIds", correlations.stream().map(UUID::toString).toList());
        summary.put("currentState", r.get("status"));
        summary.put("firstSeenAt", all.isEmpty() ? null : all.getFirst().at());
        summary.put("lastSyncedAt", r.get("lastSyncedAt"));

        List<TimelineEntry> shown = all.stream()
                .filter(e -> from == null || !e.at().isBefore(from)).filter(e -> to == null || e.at().isBefore(to))
                .filter(e -> kinds == null || kinds.contains(e.kind())).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("recordId", id.toString());
        out.put("entity", entity);
        out.put("sfId", sfId);
        out.put("erpId", erpId);
        out.put("summary", summary);
        out.put("entries", shown.subList(0, Math.min(limit, shown.size())));
        out.put("truncated", shown.size() > limit);
        return out;
    }

    /** API-33: everything under one correlation ID, oldest first. */
    public Map<String, Object> trace(UUID correlationId) {
        int fetch = MAX_ENTRIES + 1;
        List<UUID> c = List.of(correlationId);
        List<TimelineEntry> entries = new ArrayList<>(messaging.timelineForCorrelations(c, fetch));
        entries.addAll(sagas.timeline(List.of(), c, fetch));
        entries.addAll(writes.timeline(List.of(), c, fetch));
        entries.addAll(sync.timeline(List.of(), c, fetch));
        entries.addAll(platform.auditTimeline(List.of(), List.of(correlationId.toString()), fetch));
        List<TimelineEntry> all = distinct(entries);
        List<Map<String, Object>> shown = all.stream().limit(MAX_ENTRIES).map(e -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("at", e.at());
            m.put("kind", e.kind());
            m.put("ref", e.ref());
            m.put("summary", e.summary());
            m.put("status", e.status());
            return m;
        }).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("correlationId", correlationId.toString());
        out.put("entries", shown);
        out.put("truncated", all.size() > MAX_ENTRIES);
        return out;
    }

    public Map<String, Object> governor() {
        return governor.governor();
    }

    public Map<String, Object> inboxEvent(long id) {
        return found(messaging.inboxEvent(id).orElse(null), "Inbox event " + id);
    }

    /** API-32 as {@code caller} may see it: the GLOBAL row's version (API-35 expectedVersion) for admins only. */
    public Map<String, Object> governorFor(boolean admin) {
        Map<String, Object> g = new LinkedHashMap<>(governor.governor());
        if (!admin) {
            g.remove("version");
        }
        return g;
    }

    public Page inboxEvents(MessagingReads.InboxFilter f, PageRequest page, boolean payload) {
        return messaging.inboxEvents(f, page, payload);
    }

    public Page sagas(SagaReads.SagaFilter f, PageRequest page) {
        return sagas.sagas(f, page);
    }

    public Map<String, Object> saga(UUID id) {
        return found(sagas.saga(id).orElse(null), "Saga " + id);
    }

    public Page dlqMessages(MessagingReads.DlqFilter f, PageRequest page) {
        return messaging.dlqMessages(f, page);
    }

    public Map<String, Object> dlqMessage(UUID id) {
        return found(messaging.dlqMessage(id).orElse(null), "DLQ message " + id);
    }

    public Page conflicts(SyncReads.ConflictFilter f, PageRequest page) {
        return sync.conflicts(f, page);
    }

    public Map<String, Object> conflict(UUID id) {
        return found(sync.conflict(id).orElse(null), "Conflict case " + id);
    }

    public List<Map<String, Object>> fieldPolicies() {
        return sync.fieldPolicies();
    }

    public Page reconRuns(PageRequest page) {
        return recon.runs(page);
    }

    public Map<String, Object> reconRun(UUID id) {
        return found(recon.run(id).orElse(null), "Reconciliation run " + id);
    }

    public Page reconDiffs(UUID run, ReconReads.DiffFilter f, PageRequest page) {
        Page p = recon.diffs(run, f, page).orElse(null);
        if (p == null) {
            throw ApiProblemException.notFound("Reconciliation run " + run);
        }
        return p;
    }

    public Page auditEvents(PlatformReads.AuditFilter f, PageRequest page) {
        return platform.auditEvents(f, page);
    }

    /** The inbox keys of a sync record: its Salesforce and ERP IDs under the entity names each side uses. */
    static List<EntityKey> keys(Map<String, Object> record) {
        String entity = (String) record.get("entity");
        String sfId = (String) record.get("sfId");
        String erpId = (String) record.get("erpId");
        String erpEntity = switch (entity) {
            case "account" -> "customer";
            case "opportunity" -> "sales_order";
            default -> entity;
        };
        List<EntityKey> keys = new ArrayList<>(2);
        if (sfId != null) {
            keys.add(new EntityKey(entity, sfId));
        }
        if (erpId != null) {
            keys.add(new EntityKey(erpEntity, erpId));
        }
        return keys;
    }

    private static List<TimelineEntry> distinct(List<TimelineEntry> entries) {
        Set<String> seen = new HashSet<>();
        return entries.stream().filter(e -> seen.add(e.ref() + "|" + e.kind()))
                .sorted(Comparator.comparing(TimelineEntry::at).thenComparing(TimelineEntry::ref)).toList();
    }

    private static void addCorrelation(Set<UUID> into, @Nullable String id) {
        if (id != null) {
            into.add(UUID.fromString(id));
        }
    }

    private static <T> T found(@Nullable T value, String what) {
        if (value == null) {
            throw ApiProblemException.notFound(what);
        }
        return value;
    }
}
