package dev.syncbridge.ops.adapter.web;

import dev.syncbridge.ops.application.OpsReads;
import dev.syncbridge.platform.api.PageRequest;
import dev.syncbridge.platform.api.PlatformReads;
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

/** API-01, 02, 24, 32, 33, 34 (docs/11 §4). */
@RestController
@RequestMapping("/api/v1")
class OverviewController {

    private final OpsReads reads;

    OverviewController(OpsReads reads) {
        this.reads = reads;
    }

    @GetMapping("/status")
    ResponseEntity<Object> status(@RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        return OpsRequests.read(OpsRequests.reader(actor, null), reads.status());
    }

    @GetMapping("/listener/channels")
    ResponseEntity<Object> channels(@RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        return OpsRequests.read(OpsRequests.reader(actor, null), OpsRequests.items(reads.channels()));
    }

    @GetMapping("/governor")
    ResponseEntity<Object> governor(@RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        dev.syncbridge.ops.application.Caller caller = OpsRequests.reader(actor, null);
        return OpsRequests.read(caller, reads.governorFor(caller.role() == dev.syncbridge.ops.domain.OpsRole.SB_ADMIN));
    }

    @GetMapping("/field-policies")
    ResponseEntity<Object> policies(@RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        return OpsRequests.read(OpsRequests.reader(actor, null), OpsRequests.items(reads.fieldPolicies()));
    }

    @GetMapping("/traces/{correlationId}")
    ResponseEntity<Object> trace(@PathVariable UUID correlationId,
                                 @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        return OpsRequests.read(OpsRequests.reader(actor, null), reads.trace(correlationId));
    }

    @GetMapping("/audit-events")
    ResponseEntity<Object> audit(@RequestParam(required = false) @Nullable String targetType,
                                 @RequestParam(required = false) @Nullable String targetId,
                                 @RequestParam(required = false) @Nullable String actorId,
                                 @RequestParam(required = false) @Nullable String action,
                                 @RequestParam(required = false) @Nullable String outcome,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                                 @Nullable Instant from,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                                 @Nullable Instant to,
                                 @RequestParam(required = false) @Nullable Integer limit,
                                 @RequestParam(required = false) @Nullable String cursor,
                                 @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actor) {
        return OpsRequests.read(OpsRequests.reader(actor, null), reads.auditEvents(
                new PlatformReads.AuditFilter(targetType, targetId, actorId, action, outcome, from, to),
                PageRequest.of(limit, cursor)));
    }
}
