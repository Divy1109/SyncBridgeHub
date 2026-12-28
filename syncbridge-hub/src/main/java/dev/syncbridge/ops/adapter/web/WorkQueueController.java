package dev.syncbridge.ops.adapter.web;

import dev.syncbridge.messaging.api.MessagingReads;
import dev.syncbridge.ops.application.Caller;
import dev.syncbridge.ops.application.Masking;
import dev.syncbridge.ops.application.OpsReads;
import dev.syncbridge.platform.api.ApiProblemException;
import dev.syncbridge.platform.api.PageRequest;
import dev.syncbridge.recon.api.ReconReads;
import dev.syncbridge.saga.api.SagaReads;
import dev.syncbridge.sync.api.SyncReads;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The work-queue reads: API-04, 08, 11, 12, 15, 16, 21, 22, 27, 28, 29 (docs/11 §4). */
@RestController
@RequestMapping("/api/v1")
class WorkQueueController {

    private final OpsReads reads;

    WorkQueueController(OpsReads reads) {
        this.reads = reads;
    }

    @GetMapping("/backfills/{id}")
    ResponseEntity<Object> backfill(@PathVariable UUID id,
                                    @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        return OpsRequests.read(OpsRequests.reader(actor, null), reads.backfill(id));
    }

    @GetMapping("/inbox-events")
    ResponseEntity<Object> inbox(@RequestParam(required = false) @Nullable String status,
                                 @RequestParam(required = false) @Nullable String source,
                                 @RequestParam(required = false) @Nullable String entity,
                                 @RequestParam(required = false) @Nullable String entityId,
                                 @RequestParam(required = false) @Nullable UUID correlationId,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                                 @Nullable Instant from,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                                 @Nullable Instant to,
                                 @RequestParam(required = false) @Nullable String include,
                                 @RequestParam(required = false) @Nullable Integer limit,
                                 @RequestParam(required = false) @Nullable String cursor,
                                 @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        Caller caller = OpsRequests.reader(actor, null);
        boolean payload = "payload".equals(include);
        if (payload && Masking.applies(caller)) {
            throw new ApiProblemException(403, "forbidden", "Payloads are not shown to viewers");
        }
        return OpsRequests.read(caller, reads.inboxEvents(new MessagingReads.InboxFilter(status, source, entity,
                entityId, correlationId, from, to), PageRequest.of(limit, cursor), payload));
    }

    @GetMapping("/sagas")
    ResponseEntity<Object> sagas(@RequestParam(required = false) @Nullable String status,
                                 @RequestParam(required = false) @Nullable Boolean stuck,
                                 @RequestParam(required = false) @Nullable String businessKey,
                                 @RequestParam(required = false) @Nullable UUID correlationId,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                                 @Nullable Instant from,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                                 @Nullable Instant to,
                                 @RequestParam(required = false) @Nullable Integer limit,
                                 @RequestParam(required = false) @Nullable String cursor,
                                 @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        return OpsRequests.read(OpsRequests.reader(actor, null), reads.sagas(new SagaReads.SagaFilter(status, stuck,
                businessKey, correlationId, from, to), PageRequest.of(limit, cursor)));
    }

    @GetMapping("/sagas/{id}")
    ResponseEntity<Object> saga(@PathVariable UUID id,
                                @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        return OpsRequests.read(OpsRequests.reader(actor, null), reads.saga(id));
    }

    @GetMapping("/dlq-messages")
    ResponseEntity<Object> dlq(@RequestParam(required = false) @Nullable String queue,
                               @RequestParam(required = false) @Nullable String status,
                               @RequestParam(required = false) @Nullable String messageType,
                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                               @Nullable Instant from,
                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                               @Nullable Instant to,
                               @RequestParam(required = false) @Nullable Integer limit,
                               @RequestParam(required = false) @Nullable String cursor,
                               @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        return OpsRequests.read(OpsRequests.reader(actor, null), reads.dlqMessages(
                new MessagingReads.DlqFilter(queue, status, messageType, from, to), PageRequest.of(limit, cursor)));
    }

    @GetMapping("/dlq-messages/{id}")
    ResponseEntity<Object> dlqMessage(@PathVariable UUID id,
                                      @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        return OpsRequests.read(OpsRequests.reader(actor, null), reads.dlqMessage(id));
    }

    @GetMapping("/conflicts")
    ResponseEntity<Object> conflicts(@RequestParam(required = false) @Nullable String status,
                                     @RequestParam(required = false) @Nullable String entity,
                                     @RequestParam(required = false) @Nullable String caseType,
                                     @RequestParam(required = false) @Nullable Integer limit,
                                     @RequestParam(required = false) @Nullable String cursor,
                                     @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        return OpsRequests.read(OpsRequests.reader(actor, null), reads.conflicts(
                new SyncReads.ConflictFilter(status, entity, caseType), PageRequest.of(limit, cursor)));
    }

    @GetMapping("/conflicts/{id}")
    ResponseEntity<Object> conflict(@PathVariable UUID id,
                                    @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        return OpsRequests.read(OpsRequests.reader(actor, null), reads.conflict(id));
    }

    @GetMapping("/reconciliation-runs")
    ResponseEntity<Object> runs(@RequestParam(required = false) @Nullable Integer limit,
                                @RequestParam(required = false) @Nullable String cursor,
                                @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        return OpsRequests.read(OpsRequests.reader(actor, null), reads.reconRuns(PageRequest.of(limit, cursor)));
    }

    @GetMapping("/reconciliation-runs/{id}")
    ResponseEntity<Object> run(@PathVariable UUID id,
                               @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        return OpsRequests.read(OpsRequests.reader(actor, null), reads.reconRun(id));
    }

    @GetMapping("/reconciliation-runs/{id}/diffs")
    ResponseEntity<Object> diffs(@PathVariable UUID id, @RequestParam(required = false) @Nullable String status,
                                 @RequestParam(required = false) @Nullable String diffType,
                                 @RequestParam(required = false) @Nullable String entity,
                                 @RequestParam(required = false) @Nullable Integer limit,
                                 @RequestParam(required = false) @Nullable String cursor,
                                 @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        return OpsRequests.read(OpsRequests.reader(actor, null), reads.reconDiffs(id,
                new ReconReads.DiffFilter(status, diffType, entity), PageRequest.of(limit, cursor)));
    }
}
