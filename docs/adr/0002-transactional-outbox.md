# ADR-0002 · Transactional outbox with an ordered relay

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | FR-20, FR-21, NFR-01, NFR-03 · ENT-12 · WF-05 · [13 §2](../13-BUSINESS-LOGIC-AND-WORKFLOWS.md#2-concurrency-rules-and-lock-hierarchy) |

## Context
The brief (§2.6) names the dual-write failure: a state change committed in PostgreSQL and a message sent to SQS cannot be made atomic. It prescribes "Outbox row in the business transaction; relay …" and (§2.7) "SKIP LOCKED in the relay so several relay instances never double-publish". SQS FIFO keeps order only for messages *sent* in order within a message group.

## Problem
How does the hub guarantee that every state change that implies a message produces exactly one logical message, in per-aggregate order, even if the process crashes between commit and send, and even with several relay instances?

## Decision
1. Any module that needs to send a message inserts a row into `messaging.outbox_event` **in the same transaction** as its state change (via `OutboxAppender`). Nothing sends to SQS directly.
2. The relay (`messaging.relay.OutboxRelay`, role `relay`) loops every 250 ms (idle back-off to 2 s):
   - selects the **head of each message group**: the oldest unpublished row per `message_group_id` (`DISTINCT ON (message_group_id) … ORDER BY message_group_id, id`), only groups with no row currently leased;
   - claims up to 10 heads with `FOR UPDATE SKIP LOCKED`, setting `claimed_by` and `lease_until = now() + 30 s`;
   - sends them with `SendMessageBatch` (distinct groups only), `MessageGroupId = message_group_id`, `MessageDeduplicationId = outbox id`;
   - marks successes `published_at = now()`; failures get `attempts + 1`, `next_attempt_at` with exponential back-off (1 s → 5 min) and the lease is released.
3. A partial index `WHERE published_at IS NULL` serves the relay query; published rows are purged after 7 days (FR-42).

## Alternatives considered
| Option | Why not chosen |
|---|---|
| Send to SQS, then commit | A rollback after a successful send creates a phantom message |
| Commit, then send | A crash between the two loses the message silently |
| Debezium / log-based CDC on the outbox | Needs Kafka Connect or a server; brief excludes Kafka; heavy for a demo |
| Plain `SKIP LOCKED` without head-of-group | Two relays can send rows 1 and 2 of the same group in parallel; SQS may then receive 2 before 1, breaking per-record order |
| `LISTEN/NOTIFY` push instead of polling | Possible later optimisation; notifications are lost when no listener is connected, so polling would still be needed |

## Advantages
- No lost or phantom messages; atomicity comes from one local transaction.
- Per-group order is preserved even with many relay instances, because at most one row per group is in flight.
- The outbox is an audit trail of every command the hub ever sent.

## Disadvantages
- Adds polling latency (≤ 250 ms when busy) and steady database load.
- At-least-once: a crash after `SendMessageBatch` but before `published_at` is set resends the message. SQS FIFO deduplicates resends within 5 minutes; consumers must still be idempotent (ADR-0003, FR-21).
- A slow group's head blocks only that group, by design.

## Consequences
- Every consumer of hub commands is idempotent on the command ID (the ERP stores `Idempotency-Key`).
- Alarms on "oldest unpublished outbox age" (> 60 s warn) are required ([16](../16-OBSERVABILITY-AND-OPERATIONS.md)).
- Outbox payloads are immutable once inserted.

## Risks
| Risk | Mitigation |
|---|---|
| Relay down → messages pile up | Age alarm; relay is stateless and restarts in seconds |
| Lease expires while a slow send is in progress, second relay resends | Dedup ID = outbox id within SQS's 5-minute window; lease (30 s) far longer than send timeout (5 s) |
| Outbox table bloat | Partial index; daily purge of published rows older than 7 days; autovacuum settings in [10](../10-DATABASE-DESIGN.md) |

## Technical justification
The outbox is the only pattern in the brief's toolset that turns a dual write into a single local commit. Head-of-group claiming is the minimal addition that makes "several relay instances" (brief §2.7) compatible with FIFO ordering (brief §2.6 item 4).
