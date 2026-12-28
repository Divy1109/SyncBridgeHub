# ADR-0007 · Two-phase inbox: durable receipt, then ordered processing

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | FR-02, FR-03, FR-06, FR-10, FR-24 · ENT-01, ENT-02 · WF-01, WF-02, WF-07 |

## Context
The brief says the sf-listener "writes each event to inbox_event and then advances the replay-ID checkpoint" and requires `Unique (source, event_id)`. Salesforce keeps change events for 72 hours; if processing is slow or broken, the stream must still be drained and checkpointed, or events age out of the replay window.

## Problem
Should the listener also *process* events in the same transaction as the inbox insert, or should receipt and processing be separate?

## Decision
**Phase 1 — receipt (listener role).** For each batch from Pub/Sub, one transaction inserts every event into `messaging.inbox_event` with `ON CONFLICT (source, event_id) DO NOTHING` and upserts `ingest.listener_checkpoint` with the batch's last replay ID. After commit, the listener requests the next batch. No business logic runs here.

**Phase 2 — processing (consumer role).** `InboxProcessor` claims `RECEIVED` rows that are the **head of their ordering key** (`entity`, `entity_id`) — the lowest `id` not yet in an ordering-terminal status — using `FOR UPDATE SKIP LOCKED` with a 60 s lease. In one transaction it runs the validation chain, applies the change (sync record, saga start, conflict case, outbox rows, Salesforce write requests) and sets a terminal status (`PROCESSED`, `STALE`, `ECHO`, `DUPLICATE_BUSINESS_KEY`, `SKIPPED`). Failures are recorded in `messaging.message_failure` in `REQUIRES_NEW`, the row gets `attempts + 1` and `next_attempt_at` (10 s, 1 min, 5 min, 30 min, 2 h); after 5 attempts it becomes `QUARANTINED` and blocks only its own ordering key.

ERP events use the same inbox (`source = ERP_EVENT`): `ErpEventConsumer` inserts the event and deletes the SQS message after commit.

## Alternatives considered
| Option | Why not chosen |
|---|---|
| Process inside the listener transaction | Slow or failing processing delays checkpoints and risks the 72-hour window; one poison event blocks a whole channel |
| Checkpoint only after processing | Same coupling; replays large batches after every crash |
| In-memory hand-off queue | Events acknowledged to Salesforce but lost on crash |

## Advantages
- Receipt is fast and almost never fails, so replay-window risk is decoupled from business logic.
- A poison event blocks only one record, not a channel.
- Duplicates (same event ID) are removed at the door; backfill snapshots flow through the same pipeline.

## Disadvantages
- Extra latency (processing poll interval ≤ 250 ms when busy).
- Two status machines to reason about (receipt and processing).
- Inbox table grows quickly; retention is required.

## Consequences
- Per-record ordering is defined by `inbox_event.id` (a `bigint` identity assigned at insert). Only the leader listener inserts Salesforce events, in replay order, and an ERP event group is consumed one message at a time, so `id` order equals source order per record.
- Lag metrics exist for both phases: listener lag (now − last event time) and processing lag (oldest `RECEIVED` age).
- The `inbox-processing` flow can be paused without stopping receipt ([06 §5](../06-FUNCTIONAL-SPECIFICATION.md#5-flows-and-kill-switches)).

## Risks
| Risk | Mitigation |
|---|---|
| Cross-channel order (Account event processed after an Opportunity event that depends on it) | Ordering key for orders is the Opportunity; S1 ENSURE_CUSTOMER reads the Account snapshot carried in the order event, so it does not depend on Account event order |
| Quarantined head blocks later events for that record indefinitely | Alarm at first quarantine; operator retry/skip (API-09, API-10) |

## Technical justification
Separating "never lose it" from "apply it correctly" is the simplest way to honour both the brief's checkpoint-after-durable-write rule and the 72-hour retention limit.
