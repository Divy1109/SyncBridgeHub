package dev.syncbridge.ingest.application;

import dev.syncbridge.ingest.domain.BackfillRun;
import dev.syncbridge.ingest.port.CheckpointRepository;
import dev.syncbridge.ingest.port.ListenerCheckpoint;
import dev.syncbridge.ingest.port.ReplayId;
import dev.syncbridge.ingest.port.StreamEvent;
import dev.syncbridge.messaging.api.InboxWriter;
import dev.syncbridge.messaging.api.NewInboxEvent;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.IdGenerator;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** TX-01: a received batch and the channel position commit together, fenced by the listener epoch (WF-01). */
@Service
public class ListenerBatchService {

    private final StreamEventMapper mapper;
    private final InboxWriter inbox;
    private final CheckpointRepository checkpoints;
    private final BackfillRuns backfills;
    private final BackfillSettings backfill;
    private final ClockPort clock;
    private final IdGenerator ids;

    public ListenerBatchService(StreamEventMapper mapper, InboxWriter inbox, CheckpointRepository checkpoints,
                                BackfillRuns backfills, BackfillSettings backfill, ClockPort clock, IdGenerator ids) {
        this.mapper = mapper;
        this.inbox = inbox;
        this.checkpoints = checkpoints;
        this.backfills = backfills;
        this.backfill = backfill;
        this.clock = clock;
        this.ids = ids;
    }

    /**
     * FR-04, UC-10: the stored replay ID was rejected. Opens a backfill of the channel's entity over
     * {@code [last event commit − look-back, now]} ({@code now − initial window} when no event was ever stored). The
     * order platform event has no backfill: reconciliation starts missed orders (FR-34).
     */
    @Transactional
    public Optional<BackfillRun> openReplayGap(String channel) {
        String entity;
        try {
            entity = StreamEventMapper.entityOfChannel(channel);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        Instant now = clock.now();
        Instant last = checkpoints.find(channel).map(ListenerCheckpoint::lastEventCommitTs).orElse(null);
        Instant from = last == null ? now.minus(backfill.initialWindow()) : last.minus(backfill.lookBack());
        return Optional.of(backfills.open(BackfillRun.Trigger.INVALID_REPLAY_ID, entity, from, now, "system", null,
                ids.newId()));
    }

    /** Stores {@code events} (deduplicated) and moves the checkpoint to the last one; rolls back when fenced out. */
    @Transactional
    public InboxWriter.Result storeBatch(String channel, List<StreamEvent> events, long epoch, String instance) {
        List<NewInboxEvent> rows = new ArrayList<>();
        for (StreamEvent e : events) {
            rows.addAll(mapper.toInboxEvents(e));
        }
        InboxWriter.Result result = inbox.store(rows);
        StreamEvent last = events.getLast();
        @Nullable Instant commitTs = rows.isEmpty() ? null : rows.getLast().sourceTimestamp();
        if (!checkpoints.advance(channel, last.replayId(), last.eventId(), commitTs, epoch, instance)) {
            throw new LostLeadershipException(channel, epoch);
        }
        return result;
    }

    /**
     * Keep-alive: an idle channel's position moves without inbox rows (docs/12 §2.2), and the channel counts as read
     * through now, so a quiet channel shows no lag (FC-48).
     */
    @Transactional
    public void storeKeepAlive(String channel, ReplayId latest, long epoch, String instance) {
        if (!latest.isEmpty() && !checkpoints.caughtUp(channel, latest, epoch, instance)) {
            throw new LostLeadershipException(channel, epoch);
        }
    }
}
