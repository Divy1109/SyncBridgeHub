package dev.syncbridge.recon.application;

import dev.syncbridge.messaging.api.InboxActivity;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.recon.domain.DiffType;
import dev.syncbridge.recon.domain.GroupComparison;
import dev.syncbridge.recon.domain.ReconDiff;
import dev.syncbridge.recon.domain.ReconRun;
import dev.syncbridge.recon.domain.RepairAction;
import dev.syncbridge.sfwriter.api.SfWriteQueue;
import dev.syncbridge.sync.api.ReconSupport;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/**
 * Steps 2–4 and 6 of WF-11 for one entity: read both sides, pair records by ERP key, skip records in flight (RC-07),
 * compare canonical hashes per field group, apply the order rules, and store diffs page by page (TX-12).
 */
class ReconComparer {

    /** A drift found in this run that may be repaired automatically. */
    record Candidate(String entity, String recordKey, DiffType type, @Nullable String group) {
    }

    record Outcome(ReconRun.Counters counters, List<Candidate> candidates) {
    }

    /** The instants before which a change counts as settled: external sides by the clock, sync records by the DB. */
    record Settled(Instant sides, Instant records, Instant stuckBefore) {
    }

    private static final String SF = "sf";
    private static final String ERP = "erp";

    private final ReconRuns runs;
    private final ReconSupport sync;
    private final InboxActivity inbox;
    private final SfWriteQueue writes;
    private final IdGenerator ids;
    private final ReconSettings settings;

    ReconComparer(ReconRuns runs, ReconSupport sync, InboxActivity inbox, SfWriteQueue writes, IdGenerator ids,
                  ReconSettings settings) {
        this.runs = runs;
        this.sync = sync;
        this.inbox = inbox;
        this.writes = writes;
        this.ids = ids;
        this.settings = settings;
    }

    Outcome compare(ReconRun run, EntitySource src, SideReader read, Settled settled, Runnable checkTime) {
        Map<String, Map<String, Map<String, @Nullable String>>> pairs = new TreeMap<>();
        for (Map<String, @Nullable String> item : read.erpChanged(src, run.since(), settings.pageSize())) {
            pairs.computeIfAbsent(src.erpKey(item), k -> new LinkedHashMap<>()).put(ERP, item);
        }
        for (Map<String, @Nullable String> row : read.sfChanged(src, run.since())) {
            String key = row.get(src.keyField());
            if (key != null) {
                pairs.computeIfAbsent(key, k -> new LinkedHashMap<>()).put(SF, row);
            }
        }
        if (!run.full()) { // an incremental run read only what changed: fetch the other side of each record
            Set<String> sfMissing = new LinkedHashSet<>();
            pairs.forEach((k, p) -> {
                if (!p.containsKey(SF)) {
                    sfMissing.add(k);
                }
            });
            for (Map<String, @Nullable String> row : read.sfByKeys(src, sfMissing)) {
                pairs.get(row.get(src.keyField())).put(SF, row);
            }
            for (Map.Entry<String, Map<String, Map<String, @Nullable String>>> p : pairs.entrySet()) {
                if (!p.getValue().containsKey(ERP)) {
                    read.erpByKey(src, p.getKey()).ifPresent(i -> p.getValue().put(ERP, i));
                }
            }
        }
        ReconRun.Counters total = ReconRun.Counters.ZERO;
        List<Candidate> candidates = new ArrayList<>();
        List<ReconDiff> diffs = new ArrayList<>();
        List<ReconRuns.Agreed> agreed = new ArrayList<>();
        int compared = 0;
        int skipped = 0;
        int found = 0;
        for (Map.Entry<String, Map<String, Map<String, @Nullable String>>> p : pairs.entrySet()) {
            String key = p.getKey();
            Map<String, @Nullable String> sfRow = p.getValue().get(SF);
            Map<String, @Nullable String> erpItem = p.getValue().get(ERP);
            String sfId = sfRow != null ? sfRow.get("Id") : erpItem == null ? null : src.sfIdOf(erpItem);
            if (inFlight(src, sfId, key, sfRow, erpItem, settled)) {
                skipped++;
            } else if (sfRow == null && sync.bySfIdOrErpId(src.entity(), sfId, key)
                    .map(ReconSupport.RecordView::sfDeleted).orElse(false)) {
                compared++; // FC-52, BR-09: deleted in Salesforce on purpose; the ERP keeps its record, nothing to repair
            } else {
                compared++;
                for (String group : src.groups()) {
                    GroupComparison c = comparison(src, group, sfId, key, sfRow, erpItem);
                    Optional<GroupComparison.Planned> plan = c.plan();
                    if (plan.isEmpty()) {
                        agreed.add(new ReconRuns.Agreed(src.entity(), key, DiffType.FIELD_MISMATCH, group));
                        agreed.add(new ReconRuns.Agreed(src.entity(), key, DiffType.STATUS_MISMATCH, group));
                        continue;
                    }
                    GroupComparison.Planned pl = plan.get();
                    Map<String, @Nullable Object> details = c.details();
                    details.put("baseHash", sync.bySfIdOrErpId(src.entity(), sfId, key)
                            .map(v -> v.baseHashes().get(group)).orElse(null));
                    diffs.add(ReconDiff.open(ids.newId(), run.id(), src.entity(), sfId,
                            pl.type() == DiffType.MISSING_IN_ERP ? null : key, pl.type(), group, details, pl.action(),
                            pl.autoRepairable()));
                    found++;
                    if (pl.autoRepairable()) {
                        candidates.add(new Candidate(src.entity(), pl.type() == DiffType.MISSING_IN_ERP && sfId != null
                                ? sfId : key, pl.type(), group));
                    }
                }
                if (erpItem != null && "CANCELLED".equals(erpItem.get("status"))
                        && "HELD".equals(erpItem.get("reservation.status"))) {
                    Map<String, @Nullable Object> d = new LinkedHashMap<>();
                    d.put("orderStatus", erpItem.get("status"));
                    d.put("reservationId", erpItem.get("reservation.id"));
                    d.put("reservationStatus", erpItem.get("reservation.status"));
                    diffs.add(ReconDiff.open(ids.newId(), run.id(), src.entity(), sfId, key,
                            DiffType.ORPHAN_RESERVATION, null, d, RepairAction.RELEASE_RESERVATION, false));
                    found++;
                }
            }
            if (diffs.size() + agreed.size() >= settings.pageSize()) {
                runs.storePage(diffs, agreed);
                diffs.clear();
                agreed.clear();
                checkTime.run();
            }
        }
        if (!diffs.isEmpty() || !agreed.isEmpty()) {
            runs.storePage(diffs, agreed);
        }
        total = total.plus(new ReconRun.Counters(compared, found, 0, skipped, 0));
        if (src.entity().equals(EntitySources.OPPORTUNITY)) {
            Outcome rules = missedOrders(run, read, settled);
            total = total.plus(rules.counters());
            candidates.addAll(rules.candidates());
        }
        return new Outcome(total, candidates);
    }

    /** Both sides of one group, canonical, with the policy's source of truth. */
    GroupComparison comparison(EntitySource src, String group, @Nullable String sfId, String key,
                               @Nullable Map<String, @Nullable String> sfRow,
                               @Nullable Map<String, @Nullable String> erpItem) {
        ReconSupport.Canonical sfc = sfRow == null ? null : sync.canonical(src.entity(), group, src.sfValues(group, sfRow));
        ReconSupport.Canonical erpc = erpItem == null ? null
                : sync.canonical(src.entity(), group, src.erpValues(group, erpItem));
        return new GroupComparison(src.entity(), group, sfId, key, sfc == null ? null : sfc.values(),
                erpc == null ? null : erpc.values(), sfc == null ? null : sfc.hash(), erpc == null ? null : erpc.hash(),
                sync.sourceOfTruth(src.entity(), group).orElse(null));
    }

    /** RC-07 / FR-29: a record with activity on either side, or changed within the settle window, is not compared. */
    boolean inFlight(EntitySource src, @Nullable String sfId, String key, @Nullable Map<String, @Nullable String> sfRow,
                     @Nullable Map<String, @Nullable String> erpItem, Settled settled) {
        Instant sfTs = sfRow == null ? null : EntitySource.timestamp(sfRow.get("SystemModstamp"));
        Instant erpTs = erpItem == null ? null : EntitySource.timestamp(erpItem.get("updatedAt"));
        if (sfTs != null && sfTs.isAfter(settled.sides()) || erpTs != null && erpTs.isAfter(settled.sides())) {
            return true;
        }
        Optional<ReconSupport.RecordView> view = sync.bySfIdOrErpId(src.entity(), sfId, key);
        if (view.isPresent() && (view.get().busy() || view.get().updatedAt().isAfter(settled.records()))) {
            return true;
        }
        if (sfId != null && inbox.pending(src.sfInboxEntity(), sfId) || inbox.pending(src.erpInboxEntity(), key)) {
            return true;
        }
        String writeKey = src.writeKey(sfId, key);
        return writeKey != null && writes.pending(src.sobject(), writeKey);
    }

    /**
     * Step 6 rules on won Opportunities without an ERP order: no saga at all is {@code MISSING_SAGA} (auto
     * {@code START_SAGA}, FR-34); a {@code PENDING} sync status older than the stuck limit is {@code STUCK_PENDING}.
     */
    private Outcome missedOrders(ReconRun run, SideReader read, Settled settled) {
        List<Map<String, @Nullable String>> won = read.soql("SELECT Id, SB_Sync_Status__c, LastModifiedDate,"
                + " SystemModstamp FROM Opportunity WHERE IsWon = true AND SB_ERP_Order_Id__c = null"
                + (run.since() == null ? "" : " AND SystemModstamp >= " + SideReader.literal(run.since()))
                + " ORDER BY Id");
        List<ReconDiff> diffs = new ArrayList<>();
        List<ReconRuns.Agreed> agreed = new ArrayList<>();
        List<Candidate> candidates = new ArrayList<>();
        int compared = 0;
        int skipped = 0;
        for (Map<String, @Nullable String> o : won) {
            String id = java.util.Objects.requireNonNull(o.get("Id"));
            Instant modified = EntitySource.timestamp(o.get("SystemModstamp"));
            Instant lastChange = EntitySource.timestamp(o.get("LastModifiedDate"));
            boolean pending = "PENDING".equals(o.get("SB_Sync_Status__c"));
            boolean settledOpp = modified == null || !modified.isAfter(settled.sides());
            boolean stuck = pending && lastChange != null && lastChange.isBefore(settled.stuckBefore());
            if (sync.orderSagaExists(id)) {
                compared++;
                agreed.add(new ReconRuns.Agreed(EntitySources.OPPORTUNITY, id, DiffType.MISSING_SAGA, null));
                agreed.add(new ReconRuns.Agreed(EntitySources.OPPORTUNITY, id, DiffType.STUCK_PENDING, null));
                continue;
            }
            boolean busy = inbox.pending("opportunity", id)
                    || sync.bySfId(EntitySources.OPPORTUNITY, id).map(ReconSupport.RecordView::busy).orElse(false);
            if (busy || (pending ? !stuck : !settledOpp)) {
                skipped++;
                continue;
            }
            compared++;
            DiffType type = pending ? DiffType.STUCK_PENDING : DiffType.MISSING_SAGA;
            Map<String, @Nullable Object> d = new LinkedHashMap<>();
            d.put("syncStatus", o.get("SB_Sync_Status__c"));
            d.put("lastModified", o.get("LastModifiedDate"));
            d.put("saga", null);
            boolean auto = type == DiffType.MISSING_SAGA;
            diffs.add(ReconDiff.open(ids.newId(), run.id(), EntitySources.OPPORTUNITY, id, null, type, null, d,
                    RepairAction.START_SAGA, auto));
            if (auto) {
                candidates.add(new Candidate(EntitySources.OPPORTUNITY, id, type, null));
            }
        }
        if (!diffs.isEmpty() || !agreed.isEmpty()) {
            runs.storePage(diffs, agreed);
        }
        return new Outcome(new ReconRun.Counters(compared, diffs.size(), 0, skipped, 0), candidates);
    }
}
