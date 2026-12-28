package dev.syncbridge.ops.adapter.web;

import dev.syncbridge.ops.application.OpsReads;
import dev.syncbridge.platform.api.PageRequest;
import dev.syncbridge.sync.api.SyncReads;
import java.time.Instant;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** API-05, 06, 36 (docs/11 §4). */
@RestController
@RequestMapping("/api/v1/sync-records")
class RecordController {

    private final OpsReads reads;

    RecordController(OpsReads reads) {
        this.reads = reads;
    }

    @GetMapping
    ResponseEntity<Object> list(@RequestParam(required = false) @Nullable String entity,
                                @RequestParam(required = false) @Nullable String sfId,
                                @RequestParam(required = false) @Nullable String erpId,
                                @RequestParam(required = false) @Nullable UUID correlationId,
                                @RequestParam(required = false) @Nullable String status,
                                @RequestParam(required = false) @Nullable Boolean hasOpenConflict,
                                @RequestParam(required = false) @Nullable Integer limit,
                                @RequestParam(required = false) @Nullable String cursor,
                                @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        return OpsRequests.read(OpsRequests.reader(actor, null), reads.records(new SyncReads.RecordFilter(entity, sfId,
                erpId, correlationId, null, status, hasOpenConflict), PageRequest.of(limit, cursor)));
    }

    @GetMapping("/{id}")
    ResponseEntity<Object> get(@PathVariable UUID id,
                               @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        return OpsRequests.read(OpsRequests.reader(actor, null), reads.record(id));
    }

    @GetMapping("/{id}/timeline")
    ResponseEntity<Object> timeline(@PathVariable UUID id,
                                    @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                                    @Nullable Instant from,
                                    @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                                    @Nullable Instant to,
                                    @RequestParam(required = false) @Nullable String kinds,
                                    @RequestParam(defaultValue = "200") int limit,
                                    @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        Set<String> k = kinds == null || kinds.isBlank() ? null
                : Arrays.stream(kinds.split(",")).map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
        return OpsRequests.read(OpsRequests.reader(actor, null), reads.timeline(id, from, to, k, limit));
    }
}
