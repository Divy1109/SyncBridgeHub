# 13 · Business Logic and Workflows

**Status:** v0.1.1 · 14 Dec 2026
**Owner role:** Principal architect with the integration engineer · **Source of truth for:** workflows (WF-xx), state machines, concurrency rules and lock order, error classification and propagation, sequence and activity diagrams
**Related:** [06 functional spec](06-FUNCTIONAL-SPECIFICATION.md) (use cases, business rules) · [10 database](10-DATABASE-DESIGN.md) (tables, TX-xx, RC-xx) · [12 integration](12-INTEGRATION-DESIGN.md) (contracts) · ADR-0002, 0004, 0007, 0011, 0012

**Delegated requests.** Before a Salesforce data request, serialize the org charge, check the rolling window and acquire one REPAIR token in the same transaction. Refusal rolls back the reservation. Only after commit may the BFF dispatch a single request within five seconds. Report usage and limit state once, including status zero when no response arrives. Keep ambiguous charges. No Salesforce call occurs under a database lock.

## 1. Workflow catalogue

| ID | Workflow | Role | Trigger | Main tables | FR | UC |
|---|---|---|---|---|---|---|
| WF-01 | Ingest and checkpoint | listener | Pub/Sub batch | ENT-01, 02 | FR-01, 02, 03 | all SF-originated |
| WF-02 | Inbox processing | consumer | `RECEIVED` head-of-key row | ENT-01, 05, 07, 10, 08, 12 | FR-05, 06, 08–10 | UC-01, 07, 08, 16 |
| WF-03 | Order saga forward | consumer | Order event processed | ENT-10, 11, 12 | FR-16, 17 | UC-01, 04 |
| WF-04 | Saga compensation | consumer | Rejection/permanent failure before pivot, or operator | ENT-10, 11, 12 | FR-18 | UC-02 |
| WF-05 | Outbox relay | relay | Unpublished outbox rows | ENT-12 | FR-20 | all commands |
| WF-06 | ERP command consumption | consumer (erp) | Message on QUE-01 | ENT-11, 10, 13 | FR-21, 22 | UC-01–03 |
| WF-07 | ERP event intake | consumer (erp) | Message on QUE-03 | ENT-01 | FR-24 | UC-05, 06, 08, 16 |
| WF-08 | Salesforce write-back | writer | Pending write requests | ENT-08, 09 | FR-25, 26, 27 | UC-01, 05, 06, 14 |
| WF-09 | Gap detection and backfill | listener / reconciler | Gap event, invalid replay ID, operator | ENT-04, 01 | FR-04 | UC-10 |
| WF-10 | Conflict detection and resolution | consumer + ops | Concurrent changes | ENT-05, 06, 07 | FR-11–13 | UC-09 |
| WF-11 | Reconciliation and repair | reconciler | Schedule (daily 21:00 UTC) or operator | ENT-15, 16 | FR-28–30, 34 | UC-13 |
| WF-12 | DLQ ingest, inspect, replay, discard | consumer + ops | Message in a DLQ | ENT-14, 12 | FR-23 | UC-11 |
| WF-13 | Flow pause and resume | ops | Operator | ENT-17 | FR-33 | UC-12 |
| WF-14 | Saga timeout and stuck handling | consumer (sweeper) | Deadline passed | ENT-10 | FR-19 | UC-03, 04 |
| WF-15 | Leader lease and failover | all singleton roles | Startup, every 10 s | ENT-03 | FR-07 | UC-04 |
| WF-16 | Salesforce token lifecycle | salesforce | First call, 401, 60 min | memory | FR-01, 25 | — |
| WF-17 | Retention purge | reconciler | Daily 23:00 UTC | §8 of [10](10-DATABASE-DESIGN.md#8-data-retention-strategy) | FR-42 | — |

## 2. Concurrency rules and lock hierarchy

### 2.1 Rules
| ID | Rule | Mechanism |
|---|---|---|
| CR-01 | Exactly one process subscribes to Pub/Sub at a time | Lease `listener` (30 s, renew 10 s) + `leader_epoch` fencing on checkpoint writes |
| CR-02 | Events for one record are applied one at a time, in `inbox_event.id` order | Head-of-key claim with `SKIP LOCKED`; a key with a claimed or quarantined head is skipped |
| CR-03 | Commands for one aggregate are published in order, one in flight per group | Relay head-of-group claim (ADR-0002) |
| CR-04 | Commands for one aggregate are consumed one at a time | SQS FIFO does not deliver the next message of a group while one is in flight |
| CR-05 | Writes for one Salesforce record are sent one at a time | Writer skips keys with an `IN_FLIGHT` request |
| CR-06 | Every mutable shared row is updated with an optimistic version check | `version` columns on saga, sync record, conflict, policy, flow, DLQ message |
| CR-07 | **No external call while holding row locks** | Claim (lease) → commit → call → apply in a new transaction |
| CR-08 | Every handler is idempotent | Dedup keys: event ID, command ID, idempotency key, business key |
| CR-09 | Time decisions use database time | `now()` in SQL; `Clock` port in code (ArchUnit rule) |
| CR-10 | Concurrency is bounded explicitly even with virtual threads | Inbox workers 4 per process; command listener concurrency 10 (= ERP bulkhead); event listener 5; one relay loop and one writer loop per process; Hikari pool per role group ≤ 10 |

Database session settings for `syncbridge_app`: `lock_timeout = 2s`, `statement_timeout = 5s` (30 s for the reconciler and retention), `idle_in_transaction_session_timeout = 30s`.

### 2.2 Lock hierarchy
Within one transaction, rows are locked (explicitly or by `UPDATE`) **in this order only**; within a level, in primary-key order. Following one order makes deadlocks impossible between SyncBridge transactions.

| Level | Table | Typical lock |
|---|---|---|
| 1 | `platform.ops_command` | Insert / row lock on the idempotency key |
| 2 | `messaging.inbox_event` | Claimed row (`FOR UPDATE SKIP LOCKED`) |
| 3 | `messaging.dlq_message` | Status update |
| 4 | `sync.sync_record` | Version-checked update |
| 5 | `sync.conflict_case` | Upsert of open case |
| 6 | `saga.saga_instance` | Version-checked update |
| 7 | `saga.saga_step_log` | Insert / update of the current attempt |
| 8 | `recon.reconciliation_diff` | Status update |
| 9 | `sfwriter.sf_write_request` | Upsert (coalescing) |
| 10 | `messaging.outbox_event` | Insert |
| 11 | `platform.flow_control` | Read only in business transactions (updates only in TX-09 alone) |
| 12 | `platform.audit_event` | Insert (append) |

Never inside a business transaction: `salesforce.api_budget` (TX-10, autocommit), `platform.leader_lease` (TX-11, autocommit), `ingest.listener_checkpoint` (only TX-01), `messaging.message_failure` (`REQUIRES_NEW`).

### 2.3 Where each workflow sits in the hierarchy
| Workflow | Levels touched in its apply transaction |
|---|---|
| WF-02 inbox apply | 2 → 4 → 5 → 6 → 7 → 9 → 10 |
| WF-06 command outcome | 6 → 7 → 9 → 10 (and 3 for replays) |
| WF-08 write outcome | 9 (its own `IN_FLIGHT` rows) → then 4, 6, 7, 8, 10 in ascending order for the callbacks |
| WF-10 conflict resolution (ops) | 1 → 4 → 5 → 9 → 10 → 12 |
| WF-11 repair (TX-12) | 2 (missed order event) or 4 → 5 (conflict path) → 8 → 9 (repair write) |
| WF-12 DLQ replay (ops) | 1 → 3 → 10 → 12 |

WF-08 is the only transaction that takes a higher level (9) before lower ones (4, 6, 8). It cannot deadlock: the rows it holds are its own `IN_FLIGHT` requests, which no other transaction ever locks (producers only upsert `PENDING` rows — different rows, guarded by the partial unique index — and only the writer holding the batch lease touches `IN_FLIGHT` rows). Any remaining lock wait is bounded by `lock_timeout = 2s` and classified `RETRYABLE` (§3).

## 3. Error classification and propagation

### 3.1 Classes
| Class | Meaning | Examples | Handling |
|---|---|---|---|
| `RETRYABLE` | Transient; the same input may succeed later | Timeouts, connection resets, HTTP 5xx, 429, `UNABLE_TO_LOCK_ROW`, DB lock timeout, serialisation failure, governor has no token, circuit open | Back-off and retry by the owning mechanism; after the limit → quarantine/DLQ/`NEEDS_ATTENTION` |
| `PERMANENT` | The same input will fail again | Validation errors, unknown product mapping, HTTP 400/404/422, Salesforce field validation, unknown schema version | No automatic retry beyond what is needed to record it; quarantine or DLQ immediately; visible to operators |
| `BUSINESS_REJECTED` | An expected business answer, not a fault | ERP `409 out-of-stock`, `409 invalid-state` on a cancel that is already done | Drives the business path (compensation, idempotent success) |
| `POISON` | Cannot even be parsed | Malformed JSON, Avro decode failure, body > 64 KB | Recorded with raw bytes reference; DLQ/quarantine at once |
| `CONFLICT` | Optimistic version conflict | `OptimisticConflictException` | Re-read and retry locally ≤ 3 times, then `RETRYABLE` |
| `UNKNOWN` | Unexpected exception | `NullPointerException`, bug | Treated as `RETRYABLE` with the normal attempt limit, then quarantined; always logged at ERROR with stack trace |

### 3.2 Error codes (internal, stable)
`SF_TIMEOUT`, `SF_5XX`, `SF_LIMIT_EXCEEDED`, `SF_AUTH`, `SF_AUTH_CONFIG`, `SF_LOCK`, `SF_VALIDATION`, `SF_NOT_FOUND`, `SF_REPLAY_INVALID`, `ERP_TIMEOUT`, `ERP_5XX`, `ERP_429`, `ERP_CIRCUIT_OPEN`, `ERP_OUT_OF_STOCK`, `ERP_INVALID_STATE`, `ERP_VERSION_MISMATCH`, `ERP_ORDER_MISMATCH`, `ERP_VALIDATION`, `ERP_NOT_FOUND`, `DB_LOCK_TIMEOUT`, `DB_SERIALIZATION`, `DB_UNAVAILABLE`, `VALIDATION_FAILED`, `MAPPING_MISSING`, `UNKNOWN_SCHEMA_VERSION`, `DESERIALIZATION_FAILED`, `PAYLOAD_TOO_LARGE`, `OPTIMISTIC_CONFLICT`, `NOT_FOUND`, `INVALID_STATE`, `GOVERNOR_NO_TOKEN`, `RECON_TIME_LIMIT` (`PERMANENT`: a reconciliation run passed its time limit), `INTERNAL`. Each code maps to exactly one class; the mapping is a table in `platform.domain.ErrorCatalog` and is unit-tested.

### 3.3 Propagation by location
| Where it fails | Recorded in | Retry mechanism | Limit | Terminal state | Visible as |
|---|---|---|---|---|---|
| Listener receive (DB down) | Logs; listener stops requesting | Stream not acknowledged; reconnect from checkpoint | none (until replay window) | — | Listener lag alarm |
| Listener decode (`POISON`) | Inbox row with `status = QUARANTINED` and raw bytes in payload (`{ "raw": base64 }`) | none | 1 | `QUARANTINED` | Quarantine alarm, API-08 |
| Inbox processing | ENT-13 (`REQUIRES_NEW`), inbox `attempts`, `last_error_code` | `next_attempt_at` back-off 10 s, 1 min, 5 min, 30 min, 2 h | 5 attempts | `QUARANTINED` (blocks key) | API-08, alarm, record timeline |
| Relay send | Outbox `attempts`, `last_error` | Back-off 1 s → 5 min | unlimited (alarm at age 60 s) | — | Outbox age alarm |
| ERP command (retryable) | ENT-13; saga step `FAILED_RETRYABLE` | In-call retry 2×; SQS visibility back-off | 10 receives | DLQ → `dlq_message NEW`; saga deadline → `NEEDS_ATTENTION` | DLQ alarm, saga view |
| ERP command (permanent) | ENT-13; step `FAILED_PERMANENT` | none | 1 | Saga compensates (before pivot) or `NEEDS_ATTENTION` (after); message sent to DLQ | Saga view, Salesforce `FAILED`/`NEEDS_ATTENTION` |
| ERP command (`BUSINESS_REJECTED`) | Step `FAILED_PERMANENT` with code `ERP_OUT_OF_STOCK` | none | — | Compensation → `COMPENSATED` | Salesforce `FAILED` with reason |
| ERP event intake | ENT-13 | SQS redelivery | 10 receives | DLQ | DLQ alarm |
| Salesforce write (record) | `sf_write_request.sf_error_*`, ENT-13 | Back-off 5 s → 5 min | 8 attempts | `FAILED`; origins notified | Write failure alarm; saga `NEEDS_ATTENTION` |
| Salesforce write (limit) | Governor state | `LIMIT_PAUSED` 15 min | — | — | Governor alarm |
| Reconciliation repair | Diff `REPAIR_FAILED` | Operator retry (API-30) | — | `REPAIR_FAILED` | Reconciliation tab |
| Ops API | Audit `REJECTED`/`FAILED`; problem response | Client decides | — | — | LWC message |

### 3.4 What the user sees in Salesforce
| Internal outcome | `SB_Sync_Status__c` | `SB_Sync_Message__c` example |
|---|---|---|
| Saga `COMPLETED` | `SYNCED` | (empty) |
| Saga `COMPENSATED` (out of stock) | `FAILED` | "Insufficient stock for SKU-PUMP-100 (requested 10, available 6). ERP order SO-000123 cancelled." (UC-02 variant) |
| Saga `COMPENSATED` (validation) | `FAILED` | "Product SKU-VALVE-020 is not mapped to the ERP." |
| Saga `NEEDS_ATTENTION` | `NEEDS_ATTENTION` | "Confirmed in ERP as SO-000123; Salesforce update failed: FIELD_CUSTOM_VALIDATION_EXCEPTION. Support has been alerted." |
| Saga running past 2 minutes | `PENDING` (unchanged) | — (LWC record component shows the current step) |

## 4. State machines

### 4.1 Order saga (ENT-10)
```mermaid
stateDiagram-v2
    [*] --> STARTED : order event applied (unique business key)
    STARTED --> RUNNING : S1 ENSURE_CUSTOMER dispatched
    STARTED --> COMPENSATING : validation failed (only C0 runs)
    RUNNING --> RUNNING : step succeeded, next step dispatched
    RUNNING --> COMPENSATING : rejected or permanent failure before pivot / operator force
    RUNNING --> COMPLETED : S5 WRITE_BACK succeeded
    RUNNING --> NEEDS_ATTENTION : deadline passed / permanent failure after pivot
    COMPENSATING --> COMPENSATING : compensation step succeeded, next queued
    COMPENSATING --> COMPENSATED : C0 WRITE_BACK_FAILURE succeeded
    COMPENSATING --> NEEDS_ATTENTION : compensation failed permanently / deadline
    NEEDS_ATTENTION --> RUNNING : operator retry, or late success of current step
    NEEDS_ATTENTION --> COMPENSATING : operator force compensation (pivot not passed)
    COMPLETED --> [*]
    COMPENSATED --> [*]
```

Step table:
| Step | Command | On success | On `BUSINESS_REJECTED` / `PERMANENT` | Compensation needed after success |
|---|---|---|---|---|
| S1 ENSURE_CUSTOMER | MSG-01 | `context.erpCustomerId`; queue Account write `SB_ERP_Customer_Id__c` (LIVE, no wait); dispatch S2 | → C0 | none |
| S2 CREATE_ORDER | MSG-02 | `context.erpOrderId`; dispatch S3 | → C0 | C2 CANCEL_ORDER |
| S3 RESERVE_STOCK | MSG-03 | `context.reservationId`; dispatch S4 | `OUT_OF_STOCK` → C2 → C0 | C3 RELEASE_STOCK |
| S4 CONFIRM_ORDER (pivot) | MSG-04 | `pivot_passed = true`; dispatch S5 | → C3 → C2 → C0 | none (pivot) |
| S5 WRITE_BACK | write request (Opportunity) | `COMPLETED` | → `NEEDS_ATTENTION` | — |
| C3 RELEASE_STOCK | MSG-05 | next compensation | → `NEEDS_ATTENTION` | — |
| C2 CANCEL_ORDER | MSG-06 | next compensation | → `NEEDS_ATTENTION` | — |
| C0 WRITE_BACK_FAILURE | write request (`FAILED` + message) | `COMPENSATED` | → `NEEDS_ATTENTION` | — |

### 4.2 Inbox event (ENT-01)
```mermaid
stateDiagram-v2
    [*] --> RECEIVED : inserted (dedup on source, event_id)
    RECEIVED --> NEEDS_FETCH : gap event / snapshot required
    NEEDS_FETCH --> RECEIVED : record fetched
    RECEIVED --> PROCESSED : applied
    RECEIVED --> STALE : older than applied version
    RECEIVED --> ECHO : hub's own write
    RECEIVED --> DUPLICATE_BUSINESS_KEY : saga already exists
    RECEIVED --> RECEIVED : retryable failure (attempts + 1, back-off)
    RECEIVED --> QUARANTINED : 5 attempts or permanent / poison
    NEEDS_FETCH --> QUARANTINED : fetch failed 5 times
    QUARANTINED --> RECEIVED : operator retry (API-09)
    QUARANTINED --> SKIPPED : operator skip (API-10)
    PROCESSED --> [*]
    STALE --> [*]
    ECHO --> [*]
    DUPLICATE_BUSINESS_KEY --> [*]
    SKIPPED --> [*]
```

### 4.3 Salesforce write request (ENT-08), DLQ message (ENT-14), conflict case (ENT-07), diff (ENT-16)
```mermaid
stateDiagram-v2
    state "Write request" as W {
        [*] --> PENDING
        PENDING --> PENDING : coalesced (fields merged)
        PENDING --> IN_FLIGHT : batched and sent
        IN_FLIGHT --> SUCCEEDED
        IN_FLIGHT --> PENDING : retryable (attempts + 1)
        IN_FLIGHT --> FAILED : permanent or 8 attempts
    }
    state "DLQ message" as D {
        [*] --> NEW
        NEW --> REPLAY_REQUESTED : operator replay
        REPLAY_REQUESTED --> REPLAYED : applied
        REPLAY_REQUESTED --> REPLAYED_STALE : record moved on
        NEW --> DISCARDED : admin discard
    }
    state "Conflict case" as C {
        [*] --> OPEN
        OPEN --> OPEN : newer conflicting value recorded
        OPEN --> RESOLVED : operator decision applied
        OPEN --> DISMISSED : operator (ORDER_* cases)
        OPEN --> SUPERSEDED : sides converged
    }
    state "Reconciliation diff" as R {
        [*] --> OPEN
        OPEN --> REPAIR_QUEUED : auto or operator repair
        REPAIR_QUEUED --> REPAIRED
        REPAIR_QUEUED --> REPAIR_FAILED
        REPAIR_FAILED --> REPAIR_QUEUED : operator retry
        OPEN --> DISMISSED : operator
        OPEN --> AUTO_RESOLVED : re-check shows no difference
    }
```

### 4.4 Governor (ENT-09 GLOBAL) and listener channel (ENT-02)
```mermaid
stateDiagram-v2
    state "Governor" as G {
        [*] --> NORMAL
        NORMAL --> LIVE_ONLY : remaining share < 20%
        LIVE_ONLY --> WRITES_PAUSED : remaining share < 5%
        WRITES_PAUSED --> LIVE_ONLY : remaining share >= 5% (rolling window)
        LIVE_ONLY --> NORMAL : remaining share >= 25% (hysteresis)
        NORMAL --> LIMIT_PAUSED : REQUEST_LIMIT_EXCEEDED
        LIVE_ONLY --> LIMIT_PAUSED : REQUEST_LIMIT_EXCEEDED
        WRITES_PAUSED --> LIMIT_PAUSED : REQUEST_LIMIT_EXCEEDED
        LIMIT_PAUSED --> LIVE_ONLY : 15 min elapsed and probe call succeeds
    }
    state "Listener channel" as L {
        [*] --> ACTIVE
        ACTIVE --> RECONNECTING : stream error
        RECONNECTING --> ACTIVE : resubscribed from checkpoint
        RECONNECTING --> GAP_DETECTED : replay ID rejected
        GAP_DETECTED --> ACTIVE : backfill opened, resubscribed from LATEST
        ACTIVE --> STOPPED : lease lost / role disabled
        STOPPED --> ACTIVE : lease acquired
    }
```

## 5. Workflow specifications

Each workflow lists 17 attributes: purpose, trigger, role, preconditions, inputs, steps, outputs, postconditions, state changes, transactions, idempotency, ordering, errors and retries, timeouts, flow switch, observability, traceability.

### WF-01 · Ingest and checkpoint
| Attribute | Value |
|---|---|
| Purpose | Receive Salesforce events and make them durable before acknowledging progress |
| Trigger | `FetchResponse` with events (or keep-alive with `latest_replay_id`) |
| Role | `listener` (leader only) |
| Preconditions | Lease `listener` held; access token valid; checkpoint row exists or first-start rule applies |
| Inputs | Avro events with replay IDs; schema IDs |
| Steps | 1 decode each event (schema cache) → 2 explode multi-record CDC events → 3 build inbox rows (source, event ID, entity key, correlation ID — from the PE field or new) → 4 TX-01 insert with `ON CONFLICT DO NOTHING` (deliveries already stored are appended to `inbox_duplicate`, ENT-20, for FR-43) + checkpoint update with fencing → 5 commit → 6 request the next batch (`num_requested = 100`) |
| Outputs | Inbox rows `RECEIVED`; checkpoint advanced |
| Postconditions | Every acknowledged replay ID's events are in the inbox |
| State changes | Channel `ACTIVE`; inbox insertions |
| Transactions | TX-01 |
| Idempotency | `(source, event_id)` unique; re-delivery after a crash inserts nothing |
| Ordering | Single leader; batch order preserved in `id` |
| Errors and retries | DB unavailable → stop requesting, retry commit 3× (1 s, 2 s, 4 s), then close stream and reconnect from checkpoint; decode failure → `QUARANTINED` row (`POISON`); fencing update affecting 0 rows → lost leadership → stop |
| Timeouts | TX-01 statement timeout 5 s |
| Flow switch | None (by design, [06 §5](06-FUNCTIONAL-SPECIFICATION.md#5-flows-and-kill-switches)) |
| Observability | `syncbridge.listener.events.received{channel}`, `syncbridge.listener.lag.seconds{channel}`, reconnect counter; log per batch at DEBUG, per reconnect at WARN |
| Traceability | FR-01, FR-02, FR-03, FR-07 · ENT-01, ENT-02 · ADR-0007 · TS in [17](17-TESTING-STRATEGY.md) |

### WF-02 · Inbox processing
| Attribute | Value |
|---|---|
| Purpose | Apply each received event exactly once, in per-record order, through validation, echo, stale and conflict rules |
| Trigger | Head-of-key row in `RECEIVED` with `next_attempt_at <= now()` |
| Role | `consumer` (`InboxProcessor`, 4 workers per process) |
| Preconditions | Flow `inbox-processing` = RUNNING |
| Inputs | Inbox row (payload, source metadata) |
| Steps | 1 TX-02 claim up to 20 heads (distinct keys) → 2 for gap events or resync commands fetch current state (outside any transaction, governed) → 3 transform to canonical (TransformerRegistry) → 4 validation chain → 5 echo check → 6 TX-03: lock `sync_record` (version), stale check (`source_version` vs applied), three-way conflict check per field group (§6.2), decide: apply / converge / conflict → 7 produce effects (outbox command, write request, saga start, conflict case) → 8 set terminal status |
| Outputs | Effects rows; terminal inbox status |
| Postconditions | Sync record reflects the event or the event is classified with a reason |
| State changes | Inbox status; `sync_record.version + 1`; maybe new saga/conflict |
| Transactions | TX-02, TX-03, TX-08 on failure |
| Idempotency | Terminal statuses are final; re-claim after a lease expiry re-runs a transaction that either committed (then status is terminal and the row is not claimable) or rolled back |
| Ordering | CR-02 |
| Errors and retries | §3.3 row "Inbox processing" |
| Timeouts | Lease 60 s; fetch call 5 s |
| Flow switch | `inbox-processing` (claims stop; in-flight rows finish) |
| Observability | `syncbridge.inbox.processed{source,outcome}`, `syncbridge.inbox.oldest.age.seconds`, `syncbridge.inbox.quarantined` |
| Traceability | FR-05, 06, 08, 09, 10, 11 · UC-07, 08, 16 · ENT-01, 05 |

### WF-03 · Order saga forward path
| Attribute | Value |
|---|---|
| Purpose | Turn a won Opportunity into a confirmed ERP order and report it in Salesforce |
| Trigger | WF-02 applies an `ORDER_SUBMITTED` event (or reconciliation `MISSING_SAGA` repair) |
| Role | `consumer` |
| Preconditions | Flow `order-saga` RUNNING; snapshot valid (BR-02, BR-03) |
| Inputs | Snapshot (§4.4 of [12](12-INTEGRATION-DESIGN.md)), correlation ID |
| Steps | 1 insert saga `STARTED` (unique business key) in TX-03 → 2 dispatch S1 (step log + outbox) → `RUNNING` → 3 on each outcome (WF-06 → `CommandOutcomeListener`): record result, advance, dispatch next → 4 S4 success sets `pivot_passed` → 5 S5 write request → 6 on write success (`SfWriteOutcomeListener`) → `COMPLETED` |
| Outputs | ERP customer, order, reservation, confirmation; Salesforce fields |
| Postconditions | Exactly one ERP order per Opportunity; Salesforce shows `SYNCED` and `SB_ERP_Order_Id__c` |
| State changes | §4.1 |
| Transactions | TX-03 (start), TX-05 (each outcome), TX-07 (S5 outcome) |
| Idempotency | Business key; stable command IDs; ERP idempotency records |
| Ordering | One saga = one message group `order:<oppId>` |
| Errors and retries | Retryable: SQS back-off within the step deadline (15 min); permanent before pivot → WF-04; after pivot → `NEEDS_ATTENTION` |
| Timeouts | Step deadline 15 min; NFR-06 target p95 ≤ 30 s end to end |
| Flow switch | `order-saga`: new sagas stay `STARTED`, running sagas hold before dispatching their next step |
| Observability | `syncbridge.saga.completed{outcome}`, `syncbridge.saga.duration.seconds`, `syncbridge.saga.stuck` |
| Traceability | FR-16, 17 · UC-01, 04 · ENT-10, 11, 12 · ADR-0004 |

### WF-04 · Saga compensation
| Attribute | Value |
|---|---|
| Purpose | Undo completed steps in reverse order when the order cannot be completed before the pivot |
| Trigger | `BUSINESS_REJECTED`/`PERMANENT` outcome before the pivot; validation failure; operator API-14 |
| Role | `consumer` |
| Preconditions | `pivot_passed = false` |
| Inputs | Saga context (which steps succeeded) |
| Steps | 1 status `COMPENSATING`, `failure_reason` set → 2 plan compensations for succeeded steps in reverse (C3 if reserved, C2 if order created) → 3 dispatch one at a time → 4 C0 write-back of `FAILED` + message → 5 `COMPENSATED` |
| Outputs | Released reservation, cancelled order, Salesforce `FAILED` |
| Postconditions | No stock held and no live ERP order for the Opportunity |
| State changes | §4.1 |
| Transactions | TX-05, TX-07 |
| Idempotency | Release and cancel are idempotent in the ERP (already released/cancelled → 200) |
| Ordering | Same message group as the forward path |
| Errors and retries | Retryable → SQS back-off; permanent → `NEEDS_ATTENTION` + alarm |
| Timeouts | Same 15-min step deadline |
| Flow switch | `order-saga` |
| Observability | `syncbridge.saga.completed{outcome="COMPENSATED",reason}` |
| Traceability | FR-18 · UC-02 · BR-01–BR-03 |

### WF-05 · Outbox relay
| Attribute | Value |
|---|---|
| Purpose | Publish committed commands to SQS in per-group order (ADR-0002) |
| Trigger | Poll every 250 ms (idle back-off up to 2 s) |
| Role | `relay` |
| Preconditions | Flow `erp-dispatch` does not apply here (the relay always publishes; pausing dispatch stops the consumer instead) |
| Inputs | Unpublished heads of groups |
| Steps | 1 TX-04 claim ≤ 10 heads (distinct groups, `next_attempt_at <= now()`, no live lease in the group) → 2 `SendMessageBatch` → 3 mark published / record failure with back-off |
| Outputs | SQS messages |
| Postconditions | Each outbox row is sent at least once, in group order |
| State changes | `published_at`, `attempts` |
| Transactions | TX-04 |
| Idempotency | `MessageDeduplicationId = id` within SQS's 5-minute window; consumers idempotent beyond it |
| Ordering | CR-03 |
| Errors and retries | SQS errors → back-off 1 s → 5 min per row; partial batch failures handled per entry |
| Timeouts | Lease 30 s; SQS call 5 s |
| Flow switch | None |
| Observability | `syncbridge.outbox.published`, `syncbridge.outbox.oldest.age.seconds` (alarm > 60 s) |
| Traceability | FR-20 · ENT-12 · ADR-0002, 0003 |

### WF-06 · ERP command consumption
| Attribute | Value |
|---|---|
| Purpose | Execute commands against the ERP and report outcomes to their owners |
| Trigger | Message on QUE-01 |
| Role | `consumer` (erp adapter, `ErpCommandConsumer`, concurrency 10) |
| Preconditions | Flow `erp-dispatch` RUNNING; circuit not OPEN |
| Inputs | Envelope (command ID, type, payload) |
| Steps | 1 parse and validate envelope (POISON → DLQ) → 2 call ERP through the resilience stack with `Idempotency-Key = commandId` → 3 classify the response (§3.4 of [12](12-INTEGRATION-DESIGN.md)) → 4 TX-05: step log + `CommandOutcomeListener` (saga or sync) + next outbox row; replays update `dlq_message` → 5 commit → 6 delete the SQS message; retryable failure → change visibility per back-off and do not delete; permanent → send to DLQ and delete |
| Outputs | ERP state changes; outcomes |
| Postconditions | Each command's outcome recorded once |
| State changes | Saga/sync via listener |
| Transactions | TX-05, TX-08 |
| Idempotency | ERP idempotency records; step log unique `command_id`; duplicate outcome for an already-succeeded step is ignored |
| Ordering | CR-04 |
| Errors and retries | §3.3; circuit OPEN → stop polling |
| Timeouts | ERP connect 2 s / read 5 s; visibility 60 s |
| Flow switch | `erp-dispatch` (stop polling) |
| Observability | `syncbridge.erp.calls{operation,outcome}`, `syncbridge.erp.latency`, circuit state |
| Traceability | FR-21, 22 · UC-01–03 · ADR-0003 |

### WF-07 · ERP event intake
| Attribute | Value |
|---|---|
| Purpose | Bring ERP-originated changes into the hub's ordered inbox |
| Trigger | Message on QUE-03 |
| Role | `consumer` (`ErpEventConsumer`, concurrency 5) |
| Preconditions | Flow `erp-event-intake` RUNNING |
| Inputs | ERP event envelope |
| Steps | 1 parse (POISON → DLQ) → 2 TX-06 insert inbox row `ERP_EVENT` (dedup on `eventId`), entity key from the event (`sales_order`/`customer`/`product`/`price`) → 3 commit → 4 delete SQS message → WF-02 applies it (stale check by ERP `version`, BR-10 rank rule for order status) |
| Outputs | Inbox rows |
| Postconditions | Duplicates and out-of-order events are absorbed (UC-16) |
| State changes | Inbox insert |
| Transactions | TX-06 |
| Idempotency | `(ERP_EVENT, eventId)` unique |
| Ordering | FIFO group per ERP aggregate; WF-02 per-record order and version check |
| Errors and retries | DB down → no delete → redelivery |
| Timeouts | Visibility 60 s |
| Flow switch | `erp-event-intake` |
| Observability | `syncbridge.erp.events.received{type}`, duplicates counter |
| Traceability | FR-24 · UC-05, 06, 08, 16 |

### WF-08 · Salesforce write-back with batching and governor
| Attribute | Value |
|---|---|
| Purpose | Write hub results to Salesforce with as few API calls as possible, within the budget |
| Trigger | Writer loop every 500 ms, or when ≥ 50 requests are due for one sObject |
| Role | `writer` |
| Preconditions | Flow `sf-write` RUNNING; governor not `WRITES_PAUSED`/`LIMIT_PAUSED` (LIVE allowed in `LIVE_ONLY`) |
| Inputs | Due `PENDING` requests by lane priority |
| Steps | 1 pick sObject + lane with the oldest due request → 2 claim ≤ 200 requests, skipping keys with an `IN_FLIGHT` request → 3 acquire 1 token from the lane (TX-10); none → release claims, wait → 4 Composite Collections call (`Sforce-Call-Options: client=SyncBridge`) → 5 parse `Sforce-Limit-Info`, update governor → 6 TX-07: per record success/failure, notify origins, store written hashes for echo checks |
| Outputs | Salesforce field updates |
| Postconditions | Each request ends `SUCCEEDED` or `FAILED` with notification |
| State changes | §4.3 |
| Transactions | TX-10, TX-07 |
| Idempotency | Writes set absolute values; a resend after an unknown outcome is harmless |
| Ordering | CR-05 |
| Errors and retries | §2.6 of [12](12-INTEGRATION-DESIGN.md) |
| Timeouts | HTTP read 10 s; lease 60 s |
| Flow switch | `sf-write` |
| Observability | `syncbridge.sf.write.requests{lane,outcome}`, `syncbridge.sf.write.batch.size`, `syncbridge.sf.api.calls{lane}`, `syncbridge.governor.remaining.share.percent` |
| Traceability | FR-25, 26, 27 · UC-14 · ADR-0011 |

### WF-09 · Gap detection and backfill
| Attribute | Value |
|---|---|
| Purpose | Recover changes the stream cannot replay (gap events, expired or invalid replay IDs, long outages) |
| Trigger | Replay ID rejected on resubscribe; `GAP_OVERFLOW`; operator API-03; reconciliation finding |
| Role | `listener` detects (invalid replay ID); `reconciler` runs the backfill worker and the gap fetcher (`GAP_*`, `GAP_OVERFLOW`) |
| Preconditions | Flow `backfill` RUNNING; no active run for the entity |
| Inputs | Window `[last_event_commit_ts − 5 min, now]` |
| Steps | 1 insert `backfill_run PENDING` → 2 resubscribe from `LATEST` (live keeps flowing) → 3 worker counts records (`SELECT COUNT()`) → choose REST or Bulk (> 2,000) → 4 page through results under the `BACKFILL` lane → 5 insert `SF_BACKFILL` snapshot rows into the inbox → 6 mark `COMPLETED`, trigger a post-backfill reconciliation for the entity |
| Outputs | Snapshot events |
| Postconditions | All records changed in the window have been re-evaluated; stale snapshots discarded by version |
| State changes | Run lifecycle (ENT-04) |
| Transactions | Per page: inbox inserts + run counters |
| Idempotency | Snapshot event IDs are `bf:<run>:<sfId>:<SystemModstamp>`: a resumed run inserts nothing new; a new run re-reads, and its snapshots are `STALE` or change nothing |
| Ordering | Snapshots join the per-record order; version checks prevent regressions |
| Errors and retries | Each Salesforce call is tried 3× on retryable errors, then the run is `FAILED` with the error code (alarm); a dead worker's run is taken again when its lease expires; operator restarts a failed run |
| Timeouts | Bulk job poll up to 30 min |
| Flow switch | `backfill` |
| Observability | Run counters, `syncbridge.backfill.records`, alarm on `GAP_DETECTED` |
| Traceability | FR-04 · UC-10 · ENT-04 |

### WF-10 · Conflict detection and resolution
| Attribute | Value |
|---|---|
| Purpose | Decide deterministically which value wins for shared field groups |
| Trigger | WF-02 finds both sides changed a group since its base; MSG-07 returns `412 version-mismatch` |
| Role | `consumer` (detect/auto-resolve), `ops-api` (manual resolution, API-23) |
| Preconditions | Policy exists and is enabled for the group |
| Inputs | Base, incoming, other side's current values and timestamps |
| Steps | §6.2 decision diagram; manual case: operator chooses → TX-09 applies chosen values to the losing side(s) and updates the base |
| Outputs | Writes/commands to the losing side; `conflict_case` |
| Postconditions | Both sides converge to the chosen value or a case is open; nothing is lost silently |
| State changes | §4.3 conflict case |
| Transactions | TX-03, TX-09 |
| Idempotency | One open case per record/type/group; resolution checks versions |
| Ordering | Per record |
| Errors and retries | Version mismatch at resolution → `409 conflict-changed` |
| Timeouts | — |
| Flow switch | `inbox-processing` (detection); none for manual resolution |
| Observability | `syncbridge.conflicts.opened{entity,group}`, open count gauge |
| Traceability | FR-11, 12, 13, 39 · UC-09 · ADR-0012 |

### WF-11 · Reconciliation and repair
| Attribute | Value |
|---|---|
| Purpose | Find and fix drift that events missed (last line of defence, brief §2.6) |
| Trigger | Daily 21:00 UTC; operator API-26; after backfill |
| Role | `reconciler` (lease `reconciler`) |
| Preconditions | No running run; governor not paused (uses `REPAIR` lane) |
| Inputs | Salesforce snapshots (incremental by `SystemModstamp` since last run − 1 h; full weekly), ERP `modifiedSince` pages, sync records |
| Steps | 1 insert run → 2 per entity page (200): fetch both sides → hash per field group → compare with each other and with the base → 3 skip in-flight records (RC-07) → 4 insert diffs → 5 auto-repair where `auto_repairable` and flow `reconciliation-repair` RUNNING; when a repair's write or command succeeds the diff is `REPAIR_APPLIED`, and a verification read of both sides sets `REPAIRED` if the field-group hashes now match, else `REPAIR_FAILED` (FR-45) → 6 rules: Closed Won Opportunity without saga → `MISSING_SAGA` (auto `START_SAGA`); Opportunity `PENDING` > 15 min with no saga → `STUCK_PENDING`; `HELD` reservation on a `CANCELLED` order → `ORPHAN_RESERVATION` → 7 complete run, publish drift report counts |
| Outputs | Run, diffs, repairs |
| Postconditions | Agreed fields converge within one cycle (NFR-17) or a diff is visible |
| State changes | ENT-15/16 lifecycles |
| Transactions | TX-12 per page |
| Idempotency | Repairs go through normal write/command paths with their own idempotency; a drift is reported once while open (`ux_recon_diff_open`); a missed order's event has event ID `recon:<diff id>` and the saga's business key makes a second start a duplicate (BR-01) |
| Ordering | Repairs join per-record order |
| Errors and retries | Page failure → retry 3× (retryable codes); run `FAILED` with the code and no repairs (CMP-08); past the time limit `RECON_TIME_LIMIT`; a repair that fails leaves its diff `OPEN` (auto) or `REPAIR_FAILED` (write failed, no outcome within 30 min, or hashes differ on verification) |
| Timeouts | Run time limit 60 min |
| Flow switch | `reconciliation-repair` (auto repairs only) |
| Observability | `syncbridge.recon.diffs{type}`, `syncbridge.recon.duration.seconds`, last-success age alarm (> 26 h) |
| Traceability | FR-28, 29, 30, 34, 45 · UC-13 |

### WF-12 · DLQ ingest, inspect, replay, discard
| Attribute | Value |
|---|---|
| Purpose | Make poison messages visible and recoverable without losing them |
| Trigger | Message in QUE-02/QUE-04; operator API-17/18 |
| Role | `consumer` (`DlqIngestor`, lease `dlq-ingestor`); `ops-api` |
| Preconditions | — |
| Inputs | DLQ messages |
| Steps | Ingest: receive → insert `dlq_message NEW` (unique queue + SQS message ID) → commit → delete from DLQ. Replay: TX-09 status `REPLAY_REQUESTED` + outbox row (original command ID, `replayOf`) → relay → consumer → outcome marks `REPLAYED` or `REPLAYED_STALE` (target version moved on). Discard: admin, reason, `DISCARDED` |
| Outputs | Visible DLQ rows; replays |
| Postconditions | DLQ queue near empty; every poison message is in `dlq_message` |
| State changes | §4.3 |
| Transactions | TX-09 |
| Idempotency | Unique ingest key; replay allowed only from `NEW` |
| Ordering | Replays join the original group |
| Errors and retries | Ingest failures leave the message in the DLQ (alarm on DLQ age > 15 min) |
| Timeouts | — |
| Flow switch | None |
| Observability | `syncbridge.dlq.open` gauge (alarm > 0), replay counters |
| Traceability | FR-23 · UC-11 |

### WF-13 · Flow pause and resume
| Attribute | Value |
|---|---|
| Purpose | Let an operator stop one kind of work safely (maintenance, incidents) |
| Trigger | API-20 |
| Role | `ops-api`; all workers read the state |
| Preconditions | Operator role; reason |
| Inputs | Flow ID, target state, expected version |
| Steps | TX-09 update `flow_control` + audit → workers check the flow (cache 2 s) before each claim → in-flight work finishes |
| Outputs | Changed flow state |
| Postconditions | No new work of that kind starts within 2 s |
| State changes | RUNNING ↔ PAUSED |
| Transactions | TX-09 |
| Idempotency | Idempotency key; same state → no-op |
| Ordering | — |
| Errors and retries | Version mismatch → 409 |
| Timeouts | — |
| Flow switch | Is the switch |
| Observability | Gauge `syncbridge.flow.paused{flow}`; alarm if paused > 2 h |
| Traceability | FR-33 · UC-12 |

### WF-14 · Saga timeout and stuck handling
| Attribute | Value |
|---|---|
| Purpose | Surface sagas that stopped progressing (brief: "stuck sagas surfaced") |
| Trigger | Every 30 s (lease `saga-sweeper`) |
| Role | `consumer` |
| Preconditions | — |
| Inputs | Sagas with `step_deadline_at < now()` and non-terminal status |
| Steps | 1 select overdue (index) → 2 version-checked update to `NEEDS_ATTENTION` with `attention_reason = STEP_DEADLINE_EXCEEDED:<step>` → 3 queue Salesforce write `NEEDS_ATTENTION` → 4 alarm |
| Outputs | Attention state; alarm |
| Postconditions | No saga silently waits more than its deadline |
| State changes | `RUNNING/COMPENSATING/STARTED → NEEDS_ATTENTION` |
| Transactions | One per saga |
| Idempotency | Version check; already `NEEDS_ATTENTION` → skip |
| Ordering | — |
| Errors and retries | Next sweep |
| Timeouts | Deadline 15 min per step (`STARTED` while `order-saga` paused is exempt) |
| Flow switch | Paused `order-saga` suspends deadlines (they are re-armed on resume) |
| Observability | `syncbridge.saga.stuck` gauge |
| Traceability | FR-19 · UC-03, 04 |

### WF-15 · Leader lease and failover
| Attribute | Value |
|---|---|
| Purpose | Ensure singleton work (listener, reconciler, retention, sweeper, DLQ ingestor, governor refresh) runs in exactly one process |
| Trigger | Startup; every 10 s |
| Role | All processes enabling a singleton role |
| Steps | TX-11 acquire/renew; on success with a new epoch → start the work with that epoch; on failure to renew for 20 s → stop the work immediately (self-fencing) |
| Inputs / outputs | Lease row / running or standby work |
| Preconditions / postconditions | — / at most one holder whose lease has not expired |
| State changes | Holder, epoch |
| Transactions | TX-11 |
| Idempotency | Same holder renew is a no-op change of `expires_at` |
| Ordering | Epoch fences stale holders (RC-05, RC-11) |
| Errors and retries | DB unreachable → work stops after 20 s |
| Timeouts | Lease 30 s |
| Flow switch | — |
| Observability | `syncbridge.lease.holder{lease}` (1/0), takeover counter |
| Traceability | FR-07 · UC-04 |

### WF-16 · Salesforce token lifecycle
Purpose: keep one valid access token per process. Trigger: first Salesforce call, `401`, or 60-minute age. Steps: single-flight JWT mint (ADR-0009) → cache (instance URL, org ID, token) → callers wait on the in-progress mint. Errors: `invalid_grant` → `SF_AUTH_CONFIG`, `PERMANENT` (configuration) → health `DOWN` for Salesforce-dependent roles + alarm; network → retry 1 s, 5 s, 30 s. Observability: `syncbridge.sf.token.mints{outcome}`. Traceability: FR-01, FR-25, ADR-0009, RB-09.

### WF-17 · Retention purge
Purpose, schedule, rules and limits are in [10 §8](10-DATABASE-DESIGN.md#8-data-retention-strategy). Role `reconciler` under lease `retention`; DB role `syncbridge_retention`; one batch = TX-13; the lease is renewed before each batch and a lost lease ends the run; a run never exceeds 15 minutes (the next run carries on, purging is idempotent); a table that fails is logged and the run moves on; metrics `syncbridge.retention.deleted{table}` and gauge `syncbridge.retention.failed.runs` (failed runs in a row; two or more log at error level, the alarm comes with S6). The first scheduled time after start-up is the first one taken. Traceability: FR-42.

## 6. Diagrams

### 6.1 Sequence — order happy path (UC-01, worked example)
```mermaid
sequenceDiagram
    autonumber
    actor Priya as Sales rep
    participant SF as Salesforce (Apex)
    participant PS as Pub/Sub API
    participant L as Listener
    participant DB as PostgreSQL
    participant P as InboxProcessor + Saga
    participant R as Relay
    participant Q as SQS commands
    participant A as ERP adapter
    participant E as Mock ERP
    participant W as SF writer
    Priya->>SF: Stage = Closed Won (Northwind Traders)
    SF->>SF: before update: PENDING + correlation ID
    SF-->>PS: after commit: SB_Order_Submitted__e (snapshot)
    PS->>L: event (replay ID)
    L->>DB: TX-01 inbox insert + checkpoint
    P->>DB: TX-02 claim, TX-03 saga STARTED + EnsureCustomer outbox
    R->>DB: claim head of order:006J…
    R->>Q: SendMessage (dedup = outbox id)
    Q->>A: EnsureCustomer
    A->>E: PUT /customers/by-external-ref (Idempotency-Key)
    E-->>A: 201 C-000045
    A->>DB: TX-05 step SUCCEEDED + CreateSalesOrder outbox
    Note over R,E: CreateSalesOrder → SO-000123, ReserveStock → R-000077, ConfirmSalesOrder (pivot)
    A->>DB: TX-05 CONFIRM_ORDER SUCCEEDED + write request (Opportunity)
    W->>DB: claim + governor token
    W->>SF: Composite PATCH (client=SyncBridge)
    SF-->>W: success
    W->>DB: TX-07 SUCCEEDED → saga COMPLETED
    SF-->>PS: CDC OpportunityChangeEvent (commitUser = integration user)
    PS->>L: echo event
    P->>DB: classified ECHO
```

### 6.2 Decision — field-group conflict resolution
```mermaid
flowchart TD
    A["Incoming change for group G from side X"] --> B{"Policy enabled and direction allows X → other side?"}
    B -- no --> Z1["Record only (no propagation), status PROCESSED"]
    B -- yes --> C{"X value == base?"}
    C -- yes --> Z2["No change for G"]
    C -- no --> D{"Other side changed since base?"}
    D -- no --> E["Apply X value to other side; base := X value"]
    D -- yes --> F{"Both sides now equal?"}
    F -- yes --> G["Converged: base := value, no write"]
    F -- no --> H{"Strategy"}
    H -- SOURCE_OF_TRUTH --> I["Owner's value wins; write to the non-owner"]
    H -- LAST_WRITER_WINS --> J{"abs(tsX − tsOther) > tolerance?"}
    J -- yes --> K["Later timestamp wins; write to the loser"]
    J -- no --> L["Open or update conflict_case; write nothing"]
    H -- MANUAL_REVIEW --> L
```

Implementation notes (T-5.1, `ConflictResolver`):
- "base := X value" happens when the other side confirms the write (MSG-07 success, Salesforce write success, or the echo), not when the write is decided; until then the write is `pending` in `group_state`. A change on the target side that arrives before the confirmation is therefore still concurrent and goes through the strategy (FR-12 AC1).
- Before the policy checks: a value equal to the pending write to that side confirms it; a value equal to what was last seen on that side is no change.
- While a case is open, a differing change only updates the case; both sides reaching the same value supersedes it.
- A revert to the base before the other side confirmed replaces the pending write with the base value.
- The winner's values must be known to write them back; if they are not, the change goes to review instead.
- A `CONFLICT` withdraws any pending write to either side.
- Overwritten edits (FC-50): Salesforce writes are not conditional, so a user's edit committed before the hub's write lands is replaced by it, and its change event arrives after the write was confirmed. Each Salesforce side therefore keeps the hub's last accepted write and the hub's time it was accepted (`hubWrite`). A Salesforce change committed at or before that time is judged against the ERP change the hub wrote, as if seen in time: within the tolerance a case opens; clearly later, it wins and is written to both sides (Salesforce no longer holds it); clearly earlier, it is superseded. The echo of the hub's write is then no change. The acceptance time is taken when the hub reads the response, after Salesforce committed, so an edit just after the write may also be taken as overwritten: the outcome is a case or an extra write of the same value, never a lost edit. Resolving a case writes the chosen value to Salesforce whenever Salesforce holds anything else, including the hub's write.

### 6.3 Sequence — out of stock compensation (UC-02)
```mermaid
sequenceDiagram
    participant S as Saga
    participant Q as SQS / ERP adapter
    participant E as Mock ERP
    participant W as SF writer
    S->>Q: ReserveStock(SO-000123)
    Q->>E: POST /orders/SO-000123/reservations
    E-->>Q: 409 out-of-stock (SKU-PUMP-100 requested 10, available 6)
    Q->>S: BUSINESS_REJECTED → COMPENSATING
    S->>Q: CancelSalesOrder (C2)
    Q->>E: POST /orders/SO-000123/cancellation
    E-->>Q: 200 CANCELLED
    S->>W: C0 write: SB_Sync_Status__c = FAILED + reason
    W-->>S: SUCCEEDED → COMPENSATED
```

### 6.4 Sequence — ERP outage and hub crash (UC-03, UC-04)
```mermaid
sequenceDiagram
    participant A as ERP adapter
    participant CB as Circuit breaker
    participant E as Mock ERP
    participant Q as SQS
    participant H2 as Hub after restart
    A->>CB: CreateSalesOrder
    CB->>E: call (timeout 5 s) ×3 failing
    Note over CB: 50% of 20 calls failed → OPEN 30 s
    A->>Q: no delete; visibility 2 min
    A-->>A: stop polling while OPEN
    Note over A,H2: kill -9 of the hub during RESERVE_STOCK
    H2->>Q: receive ReserveStock again (visibility expired)
    H2->>E: POST reservations (same Idempotency-Key)
    E-->>H2: 201 stored response (first call had succeeded)
    H2->>H2: TX-05 step SUCCEEDED once; saga continues
```

### 6.5 Activity — inbox event processing
```mermaid
flowchart TD
    S([Claim head-of-key row]) --> P{"Flow inbox-processing RUNNING?"}
    P -- no --> X([Release claim, wait])
    P -- yes --> G{"Gap event or resync?"}
    G -- yes --> F["Fetch current record (governed)"] --> T
    G -- no --> T["Transform to canonical"]
    T --> V{"Validation chain passes?"}
    V -- no, permanent --> Q1["attempts+1 → QUARANTINED at limit"]
    V -- yes --> EC{"Echo of hub's own write?"}
    EC -- yes --> E1["ECHO"]
    EC -- no --> ST{"Older than applied version?"}
    ST -- yes --> E2["STALE"]
    ST -- no --> K{"Order event?"}
    K -- yes --> SA{"Saga exists for Opportunity?"}
    SA -- yes --> E3["DUPLICATE_BUSINESS_KEY"]
    SA -- no --> E4["Start saga → PROCESSED"]
    K -- no --> C["Conflict decision (6.2) → effects → PROCESSED"]
```

### 6.6 Data lifecycle
```mermaid
flowchart LR
    R["Received (inbox, 30 d)"] --> A["Applied (sync record, kept while linked)"]
    A --> O["Commands (outbox, 7 d) → SQS (≤ 14 d) → DLQ (≤ 14 d) → dlq_message (90 d after action)"]
    A --> W["Write requests (7 d / 30 d)"]
    A --> SG["Sagas + steps (400 d)"]
    A --> CF["Conflicts (400 d after closing)"]
    RC["Reconciliation runs + diffs (90 d)"] --> A
    AU["Audit (400 d)"]
```

## 7. Business rules → enforcement

| Rule | Enforced in | Test |
|---|---|---|
| BR-01 one saga per Opportunity | Apex transition check; `ux_saga_business` | Duplicate PE test; property test |
| BR-02 lines mapped, quantity ≥ 1 | `CanonicalOrder` builder; Apex validation | Unit + saga validation test |
| BR-03 integer minor units | Apex conversion; canonical money type; ERP CHECK | jqwik money property |
| BR-04 customer keyed by Account ID | ERPAPI-01 by external ref | Contract test |
| BR-05 stage moved after win | WF-02 on Opportunity CDC → `ORDER_STATE_CONFLICT` while the saga is `STARTED`, `RUNNING`, `COMPLETED` or `NEEDS_ATTENTION` (`OrderSagas.orderLive`); one open case per Opportunity, kept up to date; the hub's own writes are `ECHO` | `OrderStateRulesIT` (TS-007) |
| BR-06 amendments not sent | WF-02 on Amount change (the roll-up of any line change) → `ORDER_AMENDMENT_UNSUPPORTED`, same scope as BR-05; nothing is sent to the ERP | `OrderStateRulesIT` (TS-008) |
| BR-07 product/price ERP-owned | Field policy seed | Policy test |
| BR-08 address LWW 2 s | Field policy seed; conflict resolver | jqwik + UC-09 test |
| BR-09 no delete propagation | WF-02 DELETE rule: Account and Opportunity records become `SF_DELETED`; no ERP command. Reconciliation compares an `SF_DELETED` record that Salesforce no longer returns as settled: no diff, no repair (FC-52) | `OrderStateRulesIT` (TS-009), `InboxOrderingIT`, `ReconciliationIT.anOrderWhoseOpportunityWasDeletedIsNotWrittenBackToSalesforce` |
| BR-10 forward-only order status | Version and rank check in `ErpOrderStatusHandler` (MSG-10); a backward status is `STALE` | `ErpEventOrderingIT` (TS-109, UC-16) |
| BR-11 no reservation expiry | Mock ERP | Documented |
| BR-12 Apex owns `PENDING` | Apex before-update; hub never writes `PENDING` (ArchUnit-style check on write builders) | Apex test |
