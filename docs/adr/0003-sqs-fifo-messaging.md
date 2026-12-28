# ADR-0003 · SQS FIFO queues with dead-letter queues between hub and ERP

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | FR-20–FR-24, NFR-01, NFR-03 · QUE-01–04 · [12 §4](../12-INTEGRATION-DESIGN.md) |

## Context
The brief marks "AWS SQS FIFO + DLQ" as essential for "per-record ordering, decoupling, retries", wants `MessageGroupId = recordId`, and says "No Lambda, API Gateway or Kafka on purpose". The mock ERP is deliberately unreliable (random 500s, timeouts, duplicate callbacks).

## Problem
Which transport carries hub→ERP commands and ERP→hub events so that per-record order holds, ERP outages are buffered, retries are bounded and poison messages are isolated?

## Decision
| Queue | Purpose | Group ID | Dedup ID |
|---|---|---|---|
| QUE-01 `syncbridge-erp-commands.fifo` | Hub → ERP commands (MSG-01–07) | `<aggregateType>:<aggregateId>`, e.g. `order:006J…`, `customer:001J…` | outbox `id` |
| QUE-02 `syncbridge-erp-commands-dlq.fifo` | Poison commands | (kept) | (kept) |
| QUE-03 `syncbridge-erp-events.fifo` | ERP → hub events (MSG-10–13) | `<entity>:<erpId>`, e.g. `sales-order:SO-000123` | ERP `eventId` |
| QUE-04 `syncbridge-erp-events-dlq.fifo` | Poison events | (kept) | (kept) |

Settings: content-based dedup **off** (explicit IDs), `maxReceiveCount = 10`, visibility timeout 60 s, retention 14 days (both queues and DLQs), SSE-SQS encryption, long polling 20 s, consumer acknowledges (deletes) only after its database transaction commits. Retry back-off is applied by extending visibility on failure (30 s, 2 min, 10 min, 30 min, then 30 min). Hub payloads are capped at 64 KB.

Consumers use Spring Cloud AWS 4.x `@SqsListener` with manual acknowledgement. The ERP adapter (role `consumer`) is the only component that calls the ERP's HTTP API; the mock ERP publishes its events to QUE-03 through its own outbox.

## Alternatives considered
| Option | Why not chosen |
|---|---|
| SQS standard queues | No ordering; stale-event handling alone would have to restore order |
| Direct synchronous HTTP from the saga to the ERP | Couples saga progress to ERP uptime; no buffering during outages |
| Amazon MQ / RabbitMQ | brief allows RabbitMQ for local development only; a broker instance costs more than SQS at demo volume |
| Kafka / MSK | Explicitly excluded by the brief; cost |
| SNS FIFO fan-out | No second subscriber exists |

## Advantages
- Per-group ordering and broker-side deduplication (5-minute window).
- Commands survive ERP outages for 14 days; DLQ isolates poison messages after 10 receives.
- Pay-per-request; no servers.

## Disadvantages
- Head-of-line blocking inside a group: a failing command for one Opportunity holds later commands for that Opportunity until it succeeds or reaches the DLQ (by design: later steps depend on earlier ones).
- FIFO throughput limits (300 API calls per second per queue without high-throughput mode) — far above demo needs.
- Dedup window is only 5 minutes; idempotency beyond it is the consumer's job.
- Local tests need an SQS emulator (ElasticMQ, ADR-0015).

## Consequences
- DLQ contents are copied into `messaging.dlq_message` by `DlqIngestor` for inspection and replay (FR-23).
- Alarms on DLQ depth > 0 and oldest message age (brief §2.10).
- The ERP must treat `Idempotency-Key` as a durable dedup key (ERP-08).

## Risks
| Risk | Mitigation |
|---|---|
| Visibility timeout shorter than processing → duplicate delivery | 60 s visibility vs 5 s ERP read timeout; idempotent consumers |
| Poison message blocks a group for up to ~3 h (10 receives with back-off) | Operator can see the blocked group and DLQ it early (runbook RB-03) |
| Region outage | Accepted for a demo; documented in [21](../21-RISK-REGISTER-AND-FUTURE-ROADMAP.md) |

## Technical justification
FIFO groups give exactly the ordering unit the design needs (one record) with no infrastructure to run, and the DLQ + replay tooling is a named brief feature (§2.6 item 8).
