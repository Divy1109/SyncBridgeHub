# 05 · Product Requirements

**Status:** v0.1.1 · 14 Dec 2026
**Owner role:** Technical product manager · **Source of truth for:** functional requirements (FR), non-functional requirements (NFR), actors, roles and the role-permission matrix
**Related:** [01 overview](01-PROJECT-OVERVIEW.md) · [06 functional spec](06-FUNCTIONAL-SPECIFICATION.md) (use cases and behaviour) · [23 traceability](23-REQUIREMENTS-TRACEABILITY.md) · [22 assumptions](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md)

## 1. How to read this document

- **Origin tag** on every requirement: **[E]** explicit in the brief, **[D]** derived from the brief's description, **[X]** recommended enhancement, with the brief section where relevant.
- **Priority:** **M-MVP** (needed for the brief's MVP: listener, inbox, outbox, one saga, mock ERP, basic deploy, §6.1), **M** (must for v1), **S** (should), **C** (could).
- Acceptance criteria (AC) are testable statements. The tests that prove them are catalogued in [17](17-TESTING-STRATEGY.md) and linked in [23](23-REQUIREMENTS-TRACEABILITY.md).
- Numbers marked *(proposed)* are targets to measure, not claims.

## 2. Product definition

| Item | Definition |
|---|---|
| Product | SyncBridge, a Salesforce ⇄ ERP integration hub with an operations console |
| Primary use cases | Order intake (UC-01–UC-05), master data (UC-06), shared customer data (UC-07–UC-09), recovery and repair (UC-10–UC-16); full list in [06 §2](06-FUNCTIONAL-SPECIFICATION.md#2-use-case-catalogue) |
| Business objectives | OBJ-1 to OBJ-5 in [01 §3](01-PROJECT-OVERVIEW.md#3-vision-and-objectives) |
| Core capabilities | Ingest, transform, orchestrate, deliver, govern, reconcile, observe, repair |
| Functional scope | Areas A–H below |
| Non-functional expectations | §5 |
| Boundaries | [01 §5](01-PROJECT-OVERVIEW.md#5-product-boundaries) |

## 3. Actors, roles and permissions

### 3.1 Human actors

| Actor | Persona (invented) | Responsibilities | Interface | Authentication |
|---|---|---|---|---|
| Sales user | Priya, account executive | Closes Opportunities, edits Account addresses | Salesforce UI | Salesforce login (org policy) |
| Salesforce admin | Arjun | Configures custom fields, permission sets, kill switch (Custom Metadata), Named Credential, CDC entity selection | Salesforce Setup | Salesforce login + MFA (org policy) |
| Support agent (**SB_VIEWER**) | Meera | Looks up why a record has not synced; reads timelines | LWC Sync Monitor | Salesforce login; permission set `SyncBridge_Monitor_Viewer` |
| Integration engineer (**SB_OPERATOR**) | Owner | Replays DLQ messages, retries sagas and inbox events, pauses flows, resolves conflicts, triggers backfill and reconciliation | LWC Sync Monitor; ops-api | Salesforce login; permission set `SyncBridge_Monitor_Operator` |
| SyncBridge admin (**SB_ADMIN**) | Owner | Changes field policies, discards DLQ messages, rotates credentials, changes governor share | LWC (admin tab); ops-api | As operator, plus admin principal |
| ERP user | Kiran (simulated) | Edits a customer address, advances fulfilment in the mock ERP | Mock ERP admin API (demo only) | None locally; network-restricted in AWS |
| DevOps engineer | Owner | Applies and destroys Terraform, deploys, watches alarms | Terraform, GitHub Actions, AWS console | AWS IAM Identity Center or root-less IAM user with MFA; CI via OIDC |

### 3.2 System actors

| Actor | Role |
|---|---|
| Salesforce platform | Emits CDC and platform events; serves REST, Composite, Bulk API 2.0 and Pub/Sub API |
| SyncBridge integration user | The Salesforce identity the hub uses (JWT bearer flow); least-privilege permission set `SyncBridge_Integration` |
| Apex order publisher | Publishes `SB_Order_Submitted__e` when Opportunities become Closed Won |
| Mock ERP | Owns customers, products, prices, stock and sales orders; publishes ERP events |
| AWS SQS | Transports commands to the ERP adapter and ERP events to the hub |
| AWS SSM, CloudWatch, SNS | Configuration and secrets, metrics and logs, alert e-mail |
| Hub scheduler | Internal clock driving relay, sweepers, reconciliation and retention |
| GitHub Actions | Builds, tests and deploys through OIDC |

### 3.3 Role-permission matrix (ops-api and LWC)

✔ allowed · — denied (403). Every role can read only through the ops-api; nobody writes hub tables directly. "Admin" includes all operator rights.

| Operation (API) | SB_VIEWER | SB_OPERATOR | SB_ADMIN | Data boundary |
|---|:-:|:-:|:-:|---|
| View status, channels, governor, flows (API-01, 02, 19, 32) | ✔ | ✔ | ✔ | Aggregates only |
| View sync records, inbox events, sagas, traces (API-05, 06, 08, 11, 12, 33) | ✔ | ✔ | ✔ | PII fields masked for viewer (street line shown as `••• 12`) |
| View DLQ messages (API-15, 16) | ✔ (payload masked) | ✔ | ✔ | Payload unmasked for operator/admin |
| View conflicts (API-21, 22) | ✔ (values masked) | ✔ | ✔ | |
| View reconciliation runs and diffs (API-27–29) | ✔ | ✔ | ✔ | |
| View audit events (API-34) | — | ✔ | ✔ | |
| View a record timeline (API-36) | ✔ | ✔ | ✔ | Values masked for viewer, as API-33 |
| Preview a recovery action (`?dryRun=true`) | Same roles as the action | | | No state change, no audit (FR-44) |
| View field policies (API-24) | ✔ | ✔ | ✔ | |
| Retry or skip an inbox event (API-09, 10) | — | ✔ | ✔ | |
| Resync a record (API-07) | — | ✔ | ✔ | |
| Retry a saga step (API-13) | — | ✔ | ✔ | |
| Force compensation (API-14) | — | ✔ (before pivot only) | ✔ (before pivot only) | |
| Replay a DLQ message (API-17) | — | ✔ | ✔ | |
| Discard a DLQ message (API-18) | — | — | ✔ | Requires reason ≥ 10 characters |
| Pause or resume a flow (API-20) | — | ✔ | ✔ | |
| Resolve a conflict (API-23) | — | ✔ | ✔ | |
| Trigger backfill (API-03) or reconciliation (API-26) | — | ✔ | ✔ | |
| Repair or dismiss a diff (API-30, 31) | — | ✔ | ✔ | |
| Change a field policy (API-25) | — | — | ✔ | |
| Change the governor share (API-35) | — | — | ✔ | 1–90% of the org allocation |
| Change Salesforce kill switch | Salesforce admin in Setup only | | | Not exposed by ops-api |

Every mutation records an audit event with principal, role, reason and correlation ID (FR-36).

## 4. Functional requirements

Format per requirement: **ID · Name** [origin] · priority — then Objective; Actor and trigger; Preconditions; Behaviour; Postconditions; Acceptance criteria; Dependencies.

### Area A · Salesforce ingestion (component CMP-02 sf-listener)

**FR-01 · Subscribe to Salesforce change streams** [E §2.3, §2.4] · M-MVP
- Objective: receive every in-scope Salesforce change without polling.
- Actor/trigger: hub (listener role) at startup and after reconnect.
- Preconditions: integration user authorised ([14 §2](14-SECURITY-ARCHITECTURE.md)); CDC enabled for Account and Opportunity; platform event `SB_Order_Submitted__e` deployed.
- Behaviour: one Pub/Sub API gRPC subscription per channel (`/data/AccountChangeEvent`, `/data/OpportunityChangeEvent`, `/event/SB_Order_Submitted__e`), pull-based flow control requesting batches of up to 100 events; Avro payloads decoded with schemas cached by schema ID.
- Postconditions: received events handed to FR-02.
- AC: (1) a change to a subscribed field appears in the inbox within 10 s *(proposed)*; (2) no channel outside the allow-list is subscribed; (3) schema fetch happens once per schema ID per process.
- Dependencies: FR-02, FR-07, ADR-0008, ADR-0009.

**FR-02 · Durable inbox write and checkpoint** [E §2.5.1, §2.5.3] · M-MVP
- Objective: never acknowledge (checkpoint) an event before it is durable; never process an event twice.
- Actor/trigger: listener on each received batch.
- Preconditions: database reachable.
- Behaviour: in one transaction, insert every event into `inbox_event` with `ON CONFLICT (source, event_id) DO NOTHING` and upsert `listener_checkpoint(channel)` with the batch's last replay ID; commit; then request more events.
- Postconditions: each event exists exactly once in the inbox; the checkpoint never points past a non-durable event.
- AC: (1) a redelivered event creates no new row and increments `duplicate_events_total`; (2) killing the hub between insert and commit leaves neither inbox rows nor checkpoint advanced; (3) after restart the subscription resumes from the stored replay ID.
- Dependencies: FR-01, ENT-01, ENT-02, ADR-0007.

**FR-03 · Resume and reconnect** [E §2.5.1] · M-MVP
- Objective: survive network drops and Salesforce-side disconnects.
- Behaviour: on stream error, reconnect with exponential backoff (1 s, 2 s, 4 s … capped at 60 s, full jitter); resubscribe with `CUSTOM` replay from the checkpoint; refresh the OAuth token on `UNAUTHENTICATED`.
- AC: (1) after a 2-minute network partition (Toxiproxy) no event is lost and none duplicated in effects; (2) a 401 triggers one token refresh, not a reconnect storm.
- Dependencies: FR-02, WF-16.

**FR-04 · Gap detection and automatic backfill** [E §2.5.1, §2.6] · M
- Objective: recover changes that the event stream can no longer deliver.
- Trigger: (a) stored replay ID rejected or older than the 72-hour retention; (b) CDC gap events (`GAP_CREATE`, `GAP_UPDATE`, `GAP_DELETE`, `GAP_UNDELETE`, `GAP_OVERFLOW`); (c) operator request (FR-38).
- Behaviour: open a `backfill_run` with window `[last_event_commit_ts − 5 min, now]`; resubscribe from `LATEST` so live events keep flowing; query each entity by `SystemModstamp` within the window (REST query, or Bulk API 2.0 above 2,000 records *(proposed threshold)*); write each record as a `SF_BACKFILL` snapshot event into the inbox; normal processing then applies or discards it by version.
- AC: (1) with the hub stopped and the replay ID invalidated, every Account edited during the outage is applied after restart; (2) backfill writes use the BACKFILL governor lane; (3) a live event that arrives during backfill is never overwritten by an older snapshot.
- Dependencies: FR-10, FR-26, ENT-04, WF-09.

**FR-05 · Echo suppression** [D] · M-MVP
- Objective: prevent loops when the hub's own Salesforce writes come back as CDC events.
- Behaviour: every hub write sends `Sforce-Call-Options: client=SyncBridge`; an event is an echo when its `ChangeEventHeader.changeOrigin` names that client **or** `commitUser` is the integration user **and** the resulting canonical hash equals `sync_record.canonical_hash`. Echoes are stored with status `ECHO` and not propagated.
- AC: (1) writing a fulfilment status to Salesforce produces zero outbox commands; (2) a human edit made seconds after a hub write still propagates.
- Dependencies: FR-02, FR-09, FR-25.

**FR-06 · Event validation pipeline and quarantine** [E §2.7 Chain of Responsibility] · M
- Behaviour: validators in order: envelope/schema, org ID matches configuration, entity allow-list, payload size ≤ 256 KB, required fields present. A failing event is stored with status `QUARANTINED` and a reason; it never blocks the channel.
- AC: (1) an event from another org ID is quarantined; (2) a quarantined event appears in API-08 with its reason.
- Dependencies: FR-02, FR-23.

**FR-07 · Single active subscriber per channel** [E §2.9 100k tier; D] · S
- Behaviour: a listener instance subscribes to a channel only while holding that channel's lease in `leader_lease` (TTL 30 s, renewed every 10 s, fencing token incremented on takeover); checkpoint writes are conditional on the current token.
- AC: (1) two hub instances with the listener role produce one subscription per channel; (2) a paused (SIGSTOP) leader that resumes after losing the lease cannot move the checkpoint.
- Dependencies: ENT-03, WF-15.

### Area B · Sync core (CMP-03 sync-core)

**FR-08 · Canonical model and transformer registry** [E §2.4, §2.7] · M-MVP
- Behaviour: every inbound payload is transformed to a canonical record (`CanonicalCustomer`, `CanonicalOrder`, `CanonicalProduct`, `CanonicalPrice`, `CanonicalFulfilment`) by a transformer looked up in `TransformerRegistry` by (source, entity, schema version); outbound payloads are produced from canonical records. Transformers are pure functions with no I/O.
- AC: (1) adding a new entity requires a transformer and field policies but no change to core classes (NFR-16); (2) round-trip SF → canonical → ERP → canonical preserves all mapped fields (property test).
- Dependencies: ADR-0001.

**FR-09 · Sync record mapping** [E §2.8] · M-MVP
- Behaviour: one `sync_record` per (entity, sf_id) and per (entity, erp_id), holding both IDs, the last agreed canonical snapshot and hash, per-side versions and timestamps.
- AC: uniqueness enforced by database constraints; a second mapping attempt for the same pair fails with a unique violation handled as "already mapped".
- Dependencies: ENT-05.

**FR-10 · Per-record ordering and stale-event discard** [E §2.5.4, §2.6] · M-MVP
- Behaviour: events for one record are processed in source order (inbox head-of-group claiming; SQS FIFO group per record). An event whose source version is not newer than the stored version is marked `STALE` and logged, never applied.
- AC: (1) delivering ERP events v3, v2 for one customer leaves v3 applied and v2 `STALE`; (2) events for different records are processed in parallel.
- Dependencies: FR-02, FR-21, ENT-01, ENT-05.

**FR-11 · Account shipping address, both directions** [E §2.1] · M
- Behaviour: Salesforce Account shipping address ⇄ ERP customer shipping address, treated as one field group `account.shipping_address` (street, city, state, postal code, country code).
- AC: an edit on either side reaches the other within 60 s *(proposed)* when no conflict exists.
- Dependencies: FR-12, FR-25, MSG-07, MSG-11.

**FR-12 · Field-group conflict detection and policies** [E §2.5.6] · M
- Behaviour: a conflict exists only when both sides changed a field group since the last agreed snapshot (three-way comparison). The field group's policy decides: `SOURCE_OF_TRUTH` (owner side wins), `LAST_WRITER_WINS` (later source timestamp wins; changes within 2 s of each other count as concurrent and go to review), `MANUAL_REVIEW` (always to the queue). Policies are data (`field_policy`), cached for 60 s.
- AC: (1) the demo's double edit within one second produces an open `conflict_case` and no write to either side; (2) a policy change takes effect within 60 s without redeploy; (3) no field-group value is ever lost without a `conflict_case` or audit record.
- Dependencies: ENT-06, ENT-07, ADR-0012.

**FR-13 · Manual review queue** [E §2.5.6] · M
- Behaviour: open conflicts are listed with both values, the base value and timestamps; an operator picks Salesforce, ERP or a custom value with a reason; the decision is applied to the losing side(s) and audited.
- AC: a resolved conflict writes exactly once to each side that needs it and closes the case; resolving twice is idempotent.
- Dependencies: FR-12, FR-31, FR-36, API-21–23.

**FR-14 · Product and price master, ERP → Salesforce** [E §2.1] · M
- Behaviour: `ProductUpserted` and `PriceChanged` ERP events upsert `Product2` (by `SB_ERP_Product_Id__c`) and the standard-price-book `PricebookEntry`; ERP is the source of truth for these fields.
- AC: (1) a price change in the ERP reaches Salesforce within 120 s *(proposed)*; (2) a manual Salesforce edit to an ERP-owned field is reverted by the next reconciliation and reported.
- Dependencies: FR-24, FR-25, FR-28.

**FR-15 · Fulfilment status, ERP → Salesforce** [E §2.1] · M
- Behaviour: `SalesOrderStatusChanged` events (CONFIRMED, PICKING, SHIPPED, DELIVERED, CANCELLED) update `Opportunity.SB_ERP_Order_Status__c` and `SB_Last_Synced_At__c`.
- AC: out-of-order delivery (SHIPPED before PICKING) leaves SHIPPED (version check).
- Dependencies: FR-10, FR-24, FR-25.

### Area C · Order saga (CMP-04)

**FR-16 · Exactly one saga per Closed Won Opportunity** [E §2.5.5; D] · M-MVP
- Trigger: `SB_Order_Submitted__e` processed from the inbox (or a reconciliation/backfill finding of a Closed Won Opportunity with no saga).
- Behaviour: insert `saga_instance` with unique `(saga_type, business_key = sf_opportunity_id)`; a duplicate trigger finds the existing saga.
- AC: publishing the same order event twice, or with two different event IDs, creates one saga and one ERP order.
- Dependencies: FR-02, FR-40, ENT-10.

**FR-17 · Saga forward steps** [E §2.5.5] · M-MVP
- Behaviour: S1 ENSURE_CUSTOMER → S2 CREATE_ORDER → S3 RESERVE_STOCK → S4 CONFIRM_ORDER (pivot) → S5 WRITE_BACK. Each step emits one command through the outbox with `Idempotency-Key = command ID`; the step result is recorded with the next command in one transaction. State is persisted with an optimistic `version`.
- AC: (1) happy path ends `COMPLETED` with `SB_ERP_Order_Id__c`, `SB_ERP_Order_Status__c = CONFIRMED` and `SB_Sync_Status__c = SYNCED` in Salesforce; (2) `kill -9` of the hub at any step resumes to the same end state with one ERP order.
- Dependencies: FR-20, FR-21, FR-22, FR-25, ADR-0004.

**FR-18 · Compensation before the pivot** [E §2.5.5] · M
- Behaviour: a permanent failure in S2 or S3 runs compensations in reverse (C3 RELEASE_STOCK if reserved, C2 CANCEL_ORDER if created) then C0 WRITE_BACK_FAILURE (`SB_Sync_Status__c = FAILED`, reason in `SB_Sync_Message__c`). After S4 succeeds, only forward recovery is allowed.
- AC: out-of-stock at S3 ends `COMPENSATED` with the ERP order `CANCELLED`, no reservation held, and the reason visible in Salesforce.
- Dependencies: FR-17.

**FR-19 · Stuck saga detection and operator actions** [E §2.4 ops-api, §2.6] · M
- Behaviour: a saga whose current step has no result within its step timeout (default 10 min) is re-dispatched with the same command ID up to 3 times, then marked `NEEDS_ATTENTION`. Operators can retry a step or force compensation (before pivot).
- AC: (1) a saga with a lost ERP reply is completed by re-dispatch without a second order; (2) `NEEDS_ATTENTION` sagas raise an alarm.
- Dependencies: WF-14, API-11–14.

### Area D · Messaging and ERP adapter (CMP-05, CMP-06, CMP-11)

**FR-20 · Transactional outbox and relay** [E §2.5.2] · M-MVP
- Behaviour: commands are written to `outbox_event` in the business transaction; the relay leases head-of-group rows (`FOR UPDATE SKIP LOCKED`), sends them to SQS FIFO with `MessageGroupId` = aggregate key and `MessageDeduplicationId` = outbox ID, and marks them published.
- AC: (1) no command is sent for a rolled-back transaction; (2) a relay crash after send and before mark causes at most a duplicate send that SQS deduplication or the consumer suppresses; (3) two relay instances never reorder commands within a group.
- Dependencies: ENT-12, ADR-0002, ADR-0003.

**FR-21 · Idempotent consumers** [E §2.5.3, §2.7 Template Method] · M-MVP
- Behaviour: every SQS consumer extends one template: record receipt in `inbox_event`, skip if already processed, perform the effect, record completion with the state change in one transaction, then delete the message.
- AC: delivering the same SQS message three times produces one effect.
- Dependencies: ENT-01.

**FR-22 · ERP call resilience** [E §2.5.8] · M
- Behaviour: ERP calls run behind a time limiter (connect 2 s, read 5 s), bulkhead (10 concurrent), circuit breaker (20-call window, 50% failure rate, 30 s open, 3 half-open trial calls) and in-process retry (2 retries, idempotent requests only). While the breaker is open, consumers stop receiving. Errors are classified retryable (timeouts, 429, 5xx) or permanent (other 4xx).
- AC: (1) an ERP outage of 10 minutes sends nothing to the DLQ and completes all sagas after recovery; (2) a 422 goes straight to quarantine without retries.
- Dependencies: ADR-0003, [13 §3](13-BUSINESS-LOGIC-AND-WORKFLOWS.md#3-error-classification-and-propagation).

**FR-23 · DLQ, poison quarantine and replay** [E §2.5.8, §2.4 ops-api] · M
- Behaviour: SQS redrives a message to its DLQ after 10 receives; the DLQ ingestor copies each to `dlq_message` with its last recorded failure and deletes it from SQS. Permanent failures and quarantined inbox events go straight to `dlq_message`. Operators inspect, replay (re-enqueue through the outbox with a new deduplication ID and the same group) or discard (admin, with reason).
- AC: (1) a replayed message for a record that has moved on is marked `REPLAYED_STALE`, not applied; (2) failure records survive the rollback of the failing transaction (written with `REQUIRES_NEW`).
- Dependencies: ENT-13, ENT-14, API-15–18.

**FR-24 · ERP event intake** [E §2.4 diagram "SQS erp-events"] · M
- Behaviour: the hub consumes `syncbridge-erp-events.fifo` (group = ERP entity and ID) into the inbox (source `ERP_EVENT`); duplicates and out-of-order events are handled by FR-21 and FR-10.
- AC: the mock ERP's "duplicate callbacks" fault produces no duplicate Salesforce writes.
- Dependencies: FR-10, FR-21, FR-41.

### Area E · Salesforce writes (CMP-07 sf-writer)

**FR-25 · Batched upserts by External ID** [E §2.4] · M-MVP
- Behaviour: pending `sf_write_request` rows are grouped by sObject type and lane and sent as Composite sObject Collections upserts of up to 200 records by External ID (`allOrNone = false`); BACKFILL and large REPAIR batches above 2,000 records *(proposed)* use Bulk API 2.0 ingest jobs. Per-record errors are mapped back to their requests.
- AC: (1) 150 pending writes for one sObject use one API call; (2) a record-level validation error fails only that request.
- Dependencies: FR-26, FR-27, ENT-08.

**FR-26 · Salesforce API governor** [E §2.5.7] · M
- Behaviour: a token bucket sized to SyncBridge's share of the daily allocation (default 50%), updated from every response's `Sforce-Limit-Info: api-usage=used/max` header; lanes LIVE > REPAIR > BACKFILL; below 20% of the share remaining only LIVE runs; below 5% all writes pause; `REQUEST_LIMIT_EXCEEDED` pauses writes for 15 minutes and alarms.
- AC: (1) with usage forced to 85% of the share, backfill stops and live writes continue; (2) in a 24-hour soak SyncBridge never exceeds its share.
- Dependencies: ENT-09, ADR-0011.

**FR-27 · Write coalescing** [D] · S
- Behaviour: at most one pending write per (sObject, record key); a newer write merges into the pending one (newer field values win) instead of queueing a second call.
- AC: ten status changes for one Opportunity while writes are paused produce one call carrying the latest status.
- Dependencies: ENT-08.

### Area F · Reconciliation (CMP-08 reconciler)

**FR-28 · Scheduled and on-demand reconciliation with drift report** [E §2.5.9] · M
- Behaviour: nightly at 21:00 UTC (02:30 IST) *(proposed)* and on demand, for each entity in scope compare normalised canonical hashes from Salesforce (Bulk API 2.0 query), the ERP (export API) and `sync_record`; classify diffs with the types of [10](10-DATABASE-DESIGN.md) ENT-16: `MISSING_IN_ERP`, `MISSING_IN_SALESFORCE`, `FIELD_MISMATCH`, `STATUS_MISMATCH`, `MISSING_SAGA`, `STUCK_PENDING`, `ORPHAN_RESERVATION`.
- AC: planted drift of each type is reported with both sides' values.
- Dependencies: ENT-15, ENT-16, WF-11.

**FR-29 · In-flight exclusion** [E §2.14 Q12] · M
- Behaviour: records with pending inbox, outbox, write, saga or conflict activity, or modified on either side within the last 15 minutes *(proposed settle window)*, are marked `SKIPPED_IN_FLIGHT`; a diff must be seen in two consecutive runs (or a run plus an immediate re-check) before repair.
- AC: an edit made during a run never produces a repair.
- Dependencies: FR-28.

**FR-30 · Repair** [E §2.5.9] · M
- Behaviour: diffs whose field policy names a source of truth are repaired automatically through the normal write paths (REPAIR lane); others become conflict cases or wait for an operator (API-30/31).
- AC: auto-repair of a planted `FIELD_MISMATCH` on an ERP-owned price restores Salesforce and closes the diff only after post-repair verification (FR-45).
- Dependencies: FR-12, FR-25, FR-26.

### Area G · Operations (CMP-09 ops-api, CMP-14 LWC)

**FR-31 · Secured ops-api** [E §2.4 Security] · M (ships in S6; before then the ops-api is not exposed, T-3.8)
- Behaviour: every endpoint except liveness/readiness requires a valid signed JWT; roles per §3.3; default deny.
- AC: unsigned, expired, wrong-audience and wrong-role requests are refused (401/403) and logged without the token.
- Dependencies: ADR-0010, [14](14-SECURITY-ARCHITECTURE.md).

**FR-32 · Status overview** [D] · M — listener lag per channel, inbox/outbox/write backlogs and oldest ages, DLQ count, open conflicts, stuck sagas, API usage, flow states (API-01).

**FR-33 · Flow pause and resume (hub kill switch)** [E §2.4] · M — operators pause any flow in [06 §5](06-FUNCTIONAL-SPECIFICATION.md#5-flows-and-kill-switches); paused work accumulates durably and resumes in order. Pub/Sub ingestion cannot be paused through the API, so the replay window is never put at risk by a pause. AC: pausing `erp-dispatch` stops ERP calls within 5 s; resuming drains the backlog in group order.

**FR-34 · Salesforce kill switch** [E §2.5.10] · M — `SB_Integration_Setting__mdt.Order_Events_Enabled__c = false` stops the Apex publisher; Opportunities closed meanwhile are picked up by the next backfill or reconciliation run. AC: with the switch off no platform event is published, and after switching on, a reconciliation run starts the missing sagas.

**FR-35 · Correlation ID and trace lookup** [E §2.5.10; X trace endpoint] · M — a correlation ID minted in Apex (order flow) or at ingestion (other flows) travels through inbox, saga, outbox, SQS attributes, ERP headers, ERP events and Salesforce writes (`SB_Correlation_Id__c`); API-33 returns the ordered timeline. AC: one ID retrieves every hop of a demo order.

**FR-36 · Audit trail** [D] · M — every ops mutation and every automatic repair writes an append-only `audit_event`.

**FR-37 · LWC Sync Monitor** [E §2.4, §2.5.10] · M — Lightning page with tabs Overview, Records, Sagas, DLQ, Conflicts, Reconciliation; calls ops-api through an Apex controller and the `SyncBridge_OpsApi` Named Credential; actions shown only to permitted users. AC: the demo steps 4–5 (brief §2.12) run entirely from the LWC.

**FR-38 · Repair actions on blocked items** [D] · M — retry or skip a blocked/failed inbox event (skip triggers a resync of the record), resync a record from its source of truth, trigger a backfill window (API-03, 07, 09, 10).

**FR-39 · Field policy administration** [D] · S — admins view and change field-group policies (API-24, 25); changes are audited and cached for at most 60 s.

**FR-43 · Record timeline ("Sync Passport")** [X; planning reference §7] · M — for one sync record, API-36 returns every event of its life across both systems in time order (inbox receipts, saga steps, commands, ERP replies, Salesforce writes, conflicts, DLQ entries, reconciliation diffs and repairs, operator actions), joining all the correlation IDs the record has had, with a summary: attempts, duplicates blocked, conflicts, repairs, current state. Exact duplicate deliveries are recorded (ENT-20) so they can be counted. AC: for the worked example after FC-07 (same event three times) and FC-05 (timeouts), the timeline shows one ERP order, the retries and `duplicatesBlocked = 2`, and a viewer sees masked address values.

**FR-44 · Dry-run previews for recovery actions** [X; planning reference §8] · S — every recovery mutation (API-07, 09, 10, 13, 14, 17, 18, 23, 30) accepts `?dryRun=true` and returns what it would do, whether it is allowed now, and its duplicate risk, without changing anything ([11 §2.10](11-API-SPECIFICATION.md#210-dry-run-previews)). AC: a dry run of a DLQ replay for an already-applied command reports `risk = NONE` with the reason, and leaves no state change, no `ops_command` row and no audit event.

**FR-45 · Post-repair verification** [X; planning reference §6] · M — a reconciliation repair counts as done only when, after its write or command succeeds, both sides are re-read and their field-group hashes match; otherwise the diff becomes `REPAIR_FAILED` with both hashes. AC: a repair whose write succeeds but is overwritten before the re-read ends `REPAIR_FAILED`, never `REPAIRED`.

### Area H · Salesforce package and mock ERP

**FR-40 · Bulk-safe Apex order publisher** [E §2.13] · M-MVP — an Opportunity after-update trigger detects transitions into Closed Won for all records in the batch, loads line items with one SOQL query, and publishes one `SB_Order_Submitted__e` per Opportunity in one `EventBus.publish` call with *publish after commit* behaviour, a new correlation ID and a JSON snapshot (schema version 1). AC: a 200-record bulk update to Closed Won uses 1 SOQL query and 1 publish call, within governor limits; the kill switch (FR-34) is honoured.

**FR-41 · Mock ERP with chaos controls** [E §2.4] · M-MVP — a separate Spring Boot app with its own database implementing the ERP contract ([12 §3](12-INTEGRATION-DESIGN.md#3-erp-integration-mock-erp-contract)), `Idempotency-Key` replay, an outbox for its events, and fault rules: error rate, latency, timeout, commit-then-drop-reply (`COMMIT_THEN_DROP`), duplicate event, out-of-order event, stock shortage; plus a silent edit that changes ERP data without emitting an event (ERPADM-08), so reconciliation has real drift to find.

**FR-42 · Retention and purge** [D] · S — terminal rows are purged daily in batches after the periods in [10 §8](10-DATABASE-DESIGN.md#8-data-retention-strategy) *(proposed)*: 7–30 days for work rows (inbox, outbox, writes, failures, duplicate records), 90 days for DLQ, backfill and reconciliation history, 400 days for sagas, conflict cases and audit events; pending work is never purged.

## 5. Non-functional requirements

| ID | Category | Requirement | Target and status |
|---|---|---|---|
| NFR-01 | Data consistency | Effects are effectively-once over at-least-once transport | Zero duplicate ERP orders, reservations or Salesforce writes across the chaos suite (TS catalogue). Mandatory |
| NFR-02 | Reliability | No silent loss: every in-scope committed Salesforce change is applied, quarantined with a reason, or reported as drift within one reconciliation cycle | Mandatory |
| NFR-03 | Ordering | Per-record order preserved end to end; cross-record order not guaranteed | Mandatory |
| NFR-04 | Recoverability | A crash at any instruction loses no acknowledged event (RPO 0 for durable state); single-task restart recovers without manual steps | RTO ≤ 5 min in AWS *(proposed)* |
| NFR-05 | Replay safety | Listener lag alarm long before the 72-hour retention | Warn at 1 h, critical at 12 h *(proposed)* |
| NFR-06 | Performance | Closed Won → ERP order CREATED | p95 ≤ 30 s with ERP healthy *(proposed, to be measured)* |
| NFR-07 | Performance | ERP fulfilment change → Salesforce field updated | p95 ≤ 60 s *(proposed)* |
| NFR-08 | Throughput | Design point: 10,000 records (brief §2.9 tier 1). Throughput ceiling set by Developer Edition allocations (10,000 event deliveries and ~15,000 API calls per 24 h, to verify in the org) | Documented, measured in Slice 7 |
| NFR-09 | API budget | SyncBridge uses ≤ its configured share (default 50%) of the org's daily API allocation; zero `REQUEST_LIMIT_EXCEEDED` in steady state | Mandatory |
| NFR-10 | Availability | Demo: best effort, single AZ, destroyed between demo days. Production-shaped design: 99.5% monthly for ops-api and processing *(proposed, documented not deployed)* | Documented |
| NFR-11 | Security | No static AWS keys anywhere; secrets in SSM SecureString; TLS for every network hop outside localhost; least-privilege integration user; PII masked in logs | Mandatory |
| NFR-12 | Observability | Every message and log line carries a correlation ID; metrics and alarms in [16](16-OBSERVABILITY-AND-OPERATIONS.md) exist before Slice 7 ends | Mandatory |
| NFR-13 | Maintainability | Module and layer rules enforced by ArchUnit in CI; every significant decision has an ADR; docs change in the same commit as behaviour | Mandatory |
| NFR-14 | Testability | Every failure in the failure catalogue has a named automated test; tests run without an AWS account or a Salesforce org | Mandatory |
| NFR-15 | Cost | AWS demo stack (Topology A) ≤ US$1.25 per running day and ≤ US$25 per month at the expected usage of ≤ 20 running days; about US$35 if left running 24×7 ([ADR-0013](adr/0013-aws-deployment-topology.md)) *(proposed estimate, verify with the AWS Pricing Calculator)*; `terraform destroy` leaves only the Terraform state bucket | Mandatory to measure |
| NFR-16 | Extensibility | New entity sync = transformer + field policies + mapping configuration + tests, without changing core classes | Design rule |
| NFR-17 | Eventual consistency | Agreed fields converge within one reconciliation cycle (24 h) in the worst case | Mandatory |
| NFR-18 | Local development | One command starts the full stack locally (`docker compose up`); integration tests need only Docker | Mandatory |
| NFR-19 | Usability | From the LWC, an operator reaches any record's timeline in ≤ 2 interactions | *(proposed)* |
