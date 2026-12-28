# 07 · System Architecture

**Status:** v0.1.1 · 14 Dec 2026
**Owner role:** Principal architect · **Source of truth for:** architecture style, system boundaries, deployables, runtime roles, components (CMP-xx), module ownership and dependency rules, architecture diagrams
**Related:** [08 ADRs](08-ARCHITECTURE-DECISION-RECORDS.md) · [09 stack](09-TECHNOLOGY-STACK.md) · [10 data](10-DATABASE-DESIGN.md) · [12 integrations](12-INTEGRATION-DESIGN.md) · [13 workflows](13-BUSINESS-LOGIC-AND-WORKFLOWS.md) · [14 security](14-SECURITY-ARCHITECTURE.md) · [19 infrastructure](19-INFRASTRUCTURE-AND-DEPLOYMENT.md)

**Local console boundary.** The [console service](../console/LIVE.md) calls the ops API, private Salesforce allowance and isolated ERP. Security filters authenticate the caller. Only the Salesforce module charges the allowance. The deployed AWS topology is unchanged.

## 1. Architecture drivers

| Driver | Source | Architectural consequence |
|---|---|---|
| Effects must happen once over at-least-once transport | NFR-01, brief §2.6 | Inbox dedup + outbox + idempotency keys + unique business keys |
| Business state, dedup and outgoing messages must commit together | brief §2.6 "dual write" | One database shared by the modules that change sync state → one deployable |
| Per-record ordering | NFR-03 | Head-of-group claiming in the database; SQS FIFO message groups |
| Salesforce allocations are the real ceiling | brief §2.9, NFR-08/09 | A governor in front of every Salesforce call; batching; event-driven ingestion instead of polling |
| One developer, 12–15 h/week | brief §6.2 | One release unit, one database, minimal moving parts |
| Free or destroyable infrastructure | brief §0, NFR-15 | No NAT gateway, no MSK, no managed Redis; single-AZ demo |
| Explainability | brief §6.5 | Explicit SQL, documented lock order, ADR per decision |

## 2. Architecture style

| Option | Fit | Verdict |
|---|---|---|
| Single unstructured monolith | One deployable, but no boundaries; the hard parts (ingest, saga, governor) would tangle | Rejected |
| **Modular monolith ("hub") with role profiles + separate mock ERP** | One transaction for inbox → state → outbox; one release; each role can run as its own task later (brief §2.4) | **Chosen** ([ADR-0001](adr/0001-modular-hub-monolith.md)) |
| Microservices per component | Every boundary becomes a network hop and a distributed transaction (inbox in one service, saga in another) — exactly the problem the hub exists to solve; 7 pipelines for one developer | Rejected; split triggers in ADR-0001 |
| Pure event-driven choreography | No single place that knows an order's state; compensations are scattered | Rejected for the order flow ([ADR-0004](adr/0004-orchestrated-saga.md)); events still used between systems |
| Serverless (Lambda + API Gateway) | brief excludes it ("add cost and no signal"); cold starts break long-lived gRPC subscriptions | Rejected |

The hub is **event-driven at its edges** (CDC, platform events, SQS) and **orchestrated inside** (saga), with PostgreSQL as the single system of record for integration state ([ADR-0005](adr/0005-postgresql-integration-state.md)).

## 3. System context (C4 level 1)

```mermaid
flowchart LR
    SU(["Sales user"]) -->|"closes Opportunities,<br/>edits Accounts"| SF
    SA(["Salesforce admin"]) -->|"Setup, kill switch"| SF
    OP(["Operator / viewer"]) -->|"LWC Sync Monitor"| SF
    EU(["ERP user (simulated)"]) -->|"admin API (demo)"| ERP
    DEV(["DevOps engineer"]) -->|"Terraform, CI"| AWS
    SF["Salesforce org<br/>(Developer Edition)"]
    SB["SyncBridge hub"]
    ERP["Mock ERP"]
    AWS["AWS services<br/>SQS, SSM, CloudWatch, SNS"]
    SF -->|"CDC + platform events<br/>(Pub/Sub API, gRPC)"| SB
    SB -->|"REST / Composite / Bulk API 2.0<br/>(OAuth JWT bearer)"| SF
    SF -->|"Named Credential callouts<br/>(signed JWT, HTTPS)"| SB
    SB -->|"commands via SQS FIFO"| ERP
    ERP -->|"events via SQS FIFO"| SB
    SB --> AWS
    ERP --> AWS
    AWS -->|"alarm e-mail (SNS)"| OP
```

Salesforce and the ERP never talk to each other directly. Every change crosses the hub, which is the only component that knows both identities of a record.

## 4. Containers and deployables (C4 level 2)

```mermaid
flowchart TB
    subgraph SFORG["Salesforce org"]
        APEX["Apex: OrderSubmissionPublisher,<br/>OpportunityTriggerHandler"]
        PE[["SB_Order_Submitted__e"]]
        CDC[["CDC: Account, Opportunity"]]
        LWC["LWC syncMonitor +<br/>Apex SyncMonitorController"]
        NC["Named Credential<br/>SyncBridge_OpsApi"]
        APEX --> PE
        LWC --> NC
    end
    subgraph HUBC["syncbridge-hub (Spring Boot 4.2, Java 21) - one image, role profiles"]
        R1["listener"]
        R2["consumer"]
        R3["relay"]
        R4["writer"]
        R5["reconciler"]
        R6["ops-api"]
    end
    HDB[("PostgreSQL 17<br/>db syncbridge")]
    Q1[["syncbridge-erp-commands.fifo<br/>+ DLQ"]]
    Q2[["syncbridge-erp-events.fifo<br/>+ DLQ"]]
    subgraph ERPC["mock-erp (Spring Boot 4.2)"]
        EAPI["ERP REST API /erp/v1"]
        EOUT["ERP outbox relay"]
    end
    EDB[("PostgreSQL 17<br/>db erp")]
    SSM[("SSM Parameter Store")]
    CW["CloudWatch logs, metrics, alarms → SNS"]

    PE -->|gRPC| R1
    CDC -->|gRPC| R1
    R1 --> HDB
    R2 --> HDB
    R3 -->|"SendMessageBatch"| Q1
    Q1 -->|"ReceiveMessage"| R2
    R2 -->|"HTTPS + Idempotency-Key"| EAPI
    EAPI --> EDB
    EOUT --> EDB
    EOUT -->|"SendMessage"| Q2
    Q2 --> R2
    R4 -->|"Composite / Bulk API"| SFORG
    R5 -->|"SOQL query (REPAIR lane)"| SFORG
    R5 -->|"export API"| EAPI
    NC -->|"HTTPS, signed JWT"| R6
    R6 --> HDB
    R3 --> HDB
    R4 --> HDB
    R5 --> HDB
    HUBC --> SSM
    HUBC --> CW
    ERPC --> CW
```

| Deployable | Technology | Owns | Scales by |
|---|---|---|---|
| `syncbridge-hub` | Spring Boot 4.2 executable JAR in one container image; role set by `SPRING_PROFILES_ACTIVE` (`all` locally) | Database `syncbridge` | Running more tasks of a role (§6) |
| `mock-erp` | Spring Boot 4.2, separate image | Database `erp` (never read by the hub) | One task (it is a simulator) |
| Salesforce package (`force-app/`) | Apex, LWC, metadata, deployed with Salesforce CLI | Custom fields, platform event, CMDT, permission sets, Named/External Credential | Salesforce |
| Infrastructure (`infra/`) | Terraform | All AWS resources | — |

## 5. Hub components (C4 level 3)

```mermaid
flowchart LR
    subgraph HUB["syncbridge-hub"]
        PLAT["CMP-01 platform<br/>config, security, errors, correlation,<br/>clock, leases, flow control, audit"]
        ING["CMP-02 sf-listener (ingest)<br/>subscriptions, checkpoints,<br/>gap detector, backfill"]
        MSG["CMP-11 messaging<br/>inbox, outbox, failures, DLQ catalog,<br/>SQS adapters"]
        REL["CMP-05 outbox-relay<br/>(messaging.relay)"]
        SYN["CMP-03 sync-core (sync)<br/>inbox processor, transformers,<br/>sync records, conflicts"]
        SAG["CMP-04 saga orchestrator<br/>OrderSaga, timeout sweeper"]
        ERPA["CMP-06 erp-adapter (erp)<br/>command consumer, event consumer,<br/>ErpClient + Resilience4j"]
        SFW["CMP-07 sf-writer<br/>write queue, batcher"]
        SFC["CMP-10 salesforce connector<br/>OAuth JWT, REST, Composite, Bulk,<br/>Pub/Sub, API governor"]
        REC["CMP-08 reconciler<br/>extract, compare, repair"]
        OPS["CMP-09 ops-api<br/>REST /api/v1"]
    end
    ING --> MSG
    ING -.port.-> SFC
    SYN --> MSG
    SYN --> SAG
    SYN --> SFW
    SYN --> ERPA
    SAG --> MSG
    SAG --> ERPA
    SAG --> SFW
    ERPA --> MSG
    REL --> MSG
    SFW -.port.-> SFC
    REC --> SYN
    REC --> ERPA
    REC --> SFW
    REC --> MSG
    REC -.port.-> SFC
    OPS --> SYN
    OPS --> SAG
    OPS --> MSG
    OPS --> REC
    OPS --> ING
    OPS --> SFC
```

Solid arrows: compile-time dependency on another module's `application` API. Dotted arrows: the module owns a **port** interface that `salesforce` implements, so the dependency points from the adapter to the port (dependency inversion). Every module depends on `platform` (not drawn).

### 5.1 Module dependency rules (enforced by ArchUnit, [ADR-0018](adr/0018-module-boundaries-archunit.md))

| Module | May depend on | Must not depend on |
|---|---|---|
| `platform` | nothing but libraries | any other module |
| `ingest` | `platform`, `messaging` | `sync`, `saga`, `erp`, `sfwriter`, `recon`, `ops`, `salesforce` |
| `messaging` (incl. `relay`) | `platform` | every business module |
| `sync` | `platform`, `messaging`, `saga`, `erp`, `sfwriter` | `ingest`, `recon`, `ops`, `salesforce` |
| `saga` | `platform`, `messaging`, `erp`, `sfwriter` | `sync`, `ingest`, `recon`, `ops`, `salesforce` |
| `erp` | `platform`, `messaging` | `sync`, `saga`, `sfwriter`, `recon`, `ops`, `salesforce` |
| `sfwriter` | `platform` | all others (the Salesforce adapter implements its port) |
| `salesforce` | `platform`; **port packages only** of `ingest`, `sfwriter`, `recon` | their `application`/`domain` packages |
| `recon` | `platform`, `sync`, `erp`, `sfwriter`, `messaging` | `ingest`, `saga`, `ops` |
| `ops` | `application` packages of any module | `adapter` and `domain` internals of other modules |

Cross-module calls go only to another module's `application` package (its public API) or its `port` package. Outcome callbacks use interfaces owned by the callee (`erp.port.CommandOutcomeListener` for the command's owner, `erp.port.CommandOutcomeObserver` for a module that only needs the outcome, such as `sync` linking an Account on `EnsureCustomer`; `sfwriter.port.SfWriteOutcomeListener`).

### 5.2 Layering inside a module (hexagonal)

```mermaid
flowchart LR
    IN["adapter (inbound)<br/>(REST controllers,<br/>SQS listeners, schedulers)"] --> APP["application<br/>(use cases, transactions,<br/>authorisation)"]
    API["api<br/>(interfaces, commands, DTOs<br/>other modules may use)"] -.implemented by.-> APP
    APP --> DOM["domain<br/>(records, state machines,<br/>policies; no Spring, no I/O)"]
    APP --> PORT["port<br/>(interfaces the module needs)"]
    ADP["adapter<br/>(JDBC repositories, SQS, HTTP,<br/>gRPC clients)"] -.implements.-> PORT
    ADP --> DOM
```

Rules: `api` holds only what other modules may call (interfaces and immutable records, ADR-0018 rule 2); `domain` imports nothing from Spring, JDBC, AWS or HTTP; `application` owns `@Transactional` boundaries; adapters never call each other; controllers never touch repositories.

## 6. Runtime roles

| Role (profile) | Runs | Instances (demo → 100k tier) | Singleton coordination |
|---|---|---|---|
| `listener` | CMP-02 subscriptions, gap detector, backfill runner | 1 → 2 (one active per channel) | `leader_lease` per channel with fencing token |
| `consumer` | `InboxProcessor` (CMP-03), `ErpCommandConsumer` and `ErpEventConsumer` (CMP-06), `SagaTimeoutSweeper` (CMP-04), `DlqIngestor` (CMP-11) | 1 → N (parallel across records/groups) | Head-of-group claims, `SKIP LOCKED`, SQS FIFO groups |
| `relay` | CMP-05 outbox relay | 1 → 2 | Head-of-group leases |
| `writer` | CMP-07 sf-writer | 1 (Salesforce allocation is the limit) | Governor row in `salesforce.api_budget` |
| `reconciler` | CMP-08, `RetentionJob` (platform, WF-17) | 1 | `leader_lease` named `reconciler`; `retention` for the purge |
| `ops-api` | CMP-09 | 1 → 2 behind a load balancer | Stateless |
| `all` | Every role in one JVM | Local development and the low-cost EC2 demo | As above |

Every role is safe to run twice: coordination lives in PostgreSQL. A test runs two hub instances against one database (TS catalogue, [17](17-TESTING-STRATEGY.md)).

## 7. Component specifications

Each component lists: purpose · responsibilities · inputs → outputs · interfaces · dependencies · internal behaviour · data owned · failure modes · security · scalability · observability. Workflows referenced are in [13](13-BUSINESS-LOGIC-AND-WORKFLOWS.md).

### CMP-01 · platform
- **Purpose:** shared kernel used by every module.
- **Responsibilities:** typed configuration; JWT resource-server security (ops-api); RFC 9457 error mapping; correlation context (MDC + propagation helpers); `Clock` port backed by the database clock; `leader_lease` service; `flow_control` reads (cached 2 s) and writes; `audit_event` append; `ops_command` idempotency for ops mutations; JSON (Jackson 3) settings; PII masking for logs.
- **Inputs → outputs:** none of its own (library-style module).
- **Data owned:** ENT-03, ENT-17, ENT-18, ENT-19.
- **Failure modes:** database unavailable → leases cannot renew → singleton roles step down after TTL (fail safe); flow-control cache stale up to 2 s.
- **Security:** central place for authn/authz and masking; no module implements its own token parsing.
- **Observability:** emits `lease_held{name}`, `flow_state{flow}`; audit events are queryable via API-34.

### CMP-02 · sf-listener (`ingest`)
- **Purpose:** turn Salesforce change streams into durable inbox rows without loss (FR-01–07).
- **Responsibilities:** Pub/Sub subscriptions with flow control; Avro decoding with a schema cache; validation chain; inbox write + checkpoint in one transaction; reconnect with backoff; gap detection; backfill runs; channel leadership.
- **Inputs → outputs:** Pub/Sub `FetchResponse` batches → `messaging.inbox_event` rows; SOQL/Bulk query results (backfill) → snapshot inbox rows.
- **Interfaces:** owns ports `ChangeStreamPort` (subscribe/request/cancel) and `SalesforceQueryPort` (backfill queries), implemented by CMP-10; calls `messaging` `InboxWriter`.
- **Internal behaviour:** WF-01, WF-09, WF-15.
- **Data owned:** ENT-02, ENT-04.
- **Failure modes:** stream error → reconnect (FR-03); replay ID invalid → gap (FR-04); DB down → stop requesting events (no ack without durability); lag beyond retention → backfill + reconciliation.
- **Security:** org ID validation; only allow-listed channels; event payloads never logged in full.
- **Scalability:** bounded by Salesforce event delivery allocation, not CPU; one active subscriber per channel.
- **Observability:** `listener_lag_seconds{channel}` (now − last event commit time), `events_received_total{channel,result}`, `checkpoint_age_seconds`, `gap_detected_total`, `backfill_records_total`.

### CMP-03 · sync-core (`sync`)
- **Purpose:** decide what each inbound change means for the other system (FR-05, 08–15, 27 input).
- **Responsibilities:** `InboxProcessor` (head-of-group claim per record); echo suppression; version and stale checks; `TransformerRegistry`; three-way change detection; `ConflictResolver` with strategies; sync record maintenance; starting sagas for order events; emitting ERP commands (outbox) and Salesforce write requests.
- **Inputs → outputs:** inbox events → `sync_record` updates + outbox commands + `sf_write_request` rows + conflict cases + saga starts.
- **Interfaces:** application API `SyncQueryService` (for ops/recon; the recon part is `sync.api.ReconSupport`, T-5.6), `ResyncService`, `ConflictResolutionService`; implements `erp.port.CommandOutcomeListener` for address commands.
- **Internal behaviour:** WF-02, WF-10.
- **Data owned:** ENT-05, ENT-06, ENT-07.
- **Failure modes:** transformer exception → event `FAILED` after 3 attempts → DLQ catalog (source INBOX), later events of that record wait (head-of-line by design, FR-10); policy missing → defaults to `MANUAL_REVIEW` (fail safe).
- **Security:** masks PII in conflict views for viewers; validates field lengths before writing to Salesforce.
- **Scalability:** parallel across records; per-record serial.
- **Observability:** `inbox_backlog{source}`, `inbox_oldest_age_seconds`, `events_applied_total{entity,result}` (result = applied, stale, echo, duplicate, conflict), `conflicts_open`.

### CMP-04 · saga orchestrator (`saga`)
- **Purpose:** run the order saga with persisted state (FR-16–19).
- **Responsibilities:** `OrderSaga` definition (steps, compensations, pivot); `SagaOrchestrator` (advance on step results, optimistic version); `SagaTimeoutSweeper`; operator retry/compensate.
- **Inputs → outputs:** saga start (from sync) and step outcomes (from erp, sfwriter) → next commands (outbox) and write-backs (sf_write_request).
- **Interfaces:** application API `SagaQueryService`, `SagaCommandService`; implements `erp.port.CommandOutcomeListener` and `sfwriter.port.SfWriteOutcomeListener` for its commands.
- **Internal behaviour:** WF-03, WF-04, WF-14.
- **Data owned:** ENT-10, ENT-11.
- **Failure modes:** concurrent outcome for the same saga → optimistic version conflict → retry the outcome handling (≤ 3) ; result for an old step (late reply) → ignored and logged; compensation failure → `NEEDS_ATTENTION`.
- **Scalability:** one row per order; contention only per saga.
- **Observability:** `saga_active{status,step}`, `saga_completed_total{outcome}`, `saga_duration_seconds`, `saga_stuck`.

### CMP-05 · outbox-relay (`messaging.relay`)
- **Purpose:** publish committed commands to SQS without dual writes (FR-20).
- **Responsibilities:** lease head-of-group unpublished rows; `SendMessageBatch` (≤ 10); mark published by claim token; release leases on failure; respect `flow_control` for `erp-dispatch`? (No: pausing is applied at the consumer so commands stay inspectable in SQS; the relay always publishes.)
- **Inputs → outputs:** `outbox_event` → SQS FIFO messages.
- **Data owned:** none (updates `outbox_event` columns via messaging repository).
- **Failure modes:** SQS unavailable → leases expire, rows retried with backoff; partial batch failure → only failed entries released; crash after send → duplicate send absorbed by SQS deduplication (5 minutes) or consumer inbox.
- **Observability:** `outbox_backlog`, `outbox_oldest_unpublished_age_seconds`, `relay_send_total{result}`.

### CMP-06 · erp-adapter (`erp`)
- **Purpose:** execute ERP commands idempotently and receive ERP events (FR-21, 22, 24).
- **Responsibilities:** `ErpCommandConsumer` (template `AbstractIdempotentConsumer`), `ErpEventConsumer` (into inbox), `ErpClient` port + `HttpErpClient` adapter with Resilience4j (time limiter, bulkhead, circuit breaker, retry), error classification, breaker-aware polling, outcome dispatch to `CommandOutcomeListener`s by command type, export queries for reconciliation.
- **Inputs → outputs:** SQS commands → ERP HTTP calls → outcome callbacks; SQS ERP events → inbox rows.
- **Data owned:** none (uses messaging inbox/failure tables).
- **Failure modes:** in [13 §3](13-BUSINESS-LOGIC-AND-WORKFLOWS.md#3-error-classification-and-propagation).
- **Security:** ERP base URL and credentials (a shared bearer token for the mock) from SSM; TLS in AWS.
- **Observability:** `erp_call_duration_seconds{operation,outcome}`, `erp_circuit_state`, `erp_bulkhead_available`, `sqs_receive_total{queue}`.

### CMP-07 · sf-writer (`sfwriter`)
- **Purpose:** apply changes to Salesforce in few, governed API calls (FR-25, 27).
- **Responsibilities:** `SfWriteQueue` (enqueue with coalescing), `SfWriteBatcher` (group by sObject/lane, ≤ 200 per Composite call), Bulk API 2.0 for large batches, per-record result mapping, outcome dispatch to `SfWriteOutcomeListener`s, respect flow `sf-write`.
- **Data owned:** ENT-08.
- **Failure modes:** governor denies → wait (no error); `REQUEST_LIMIT_EXCEEDED` → governor pause; record validation error → request `FAILED_PERMANENT`, outcome to listener; `UNABLE_TO_LOCK_ROW` → retry with backoff.
- **Observability:** `sf_write_backlog{lane}`, `sf_write_oldest_age_seconds`, `sf_write_records_total{result}`, `sf_api_calls_total{api}`.

### CMP-08 · reconciler (`recon`)
- **Purpose:** last line of defence against drift (FR-28–30).
- **Responsibilities:** schedule (leader), extract from Salesforce (paged REST SOQL `queryAll` on the REPAIR lane; Bulk API 2.0 is a future option above demo volumes) and ERP (export API), normalise to canonical hashes, compare three ways (SF, ERP, sync record), in-flight exclusion, classify diffs, plan repairs per policy, start missing order sagas, retention job.
- **Data owned:** ENT-15, ENT-16.
- **Interfaces:** uses `sync.api.ReconSupport` (canonical hashes, the sync map, policies, drift cases), `erp.api.ErpExports` (ERPAPI-11 to 16), `messaging.api.InboxActivity` and `InboxWriter`, `sfwriter.api.SfWriteQueue`; port `recon.port.SalesforceRecords` (SOQL on the REPAIR lane) is implemented by the salesforce adapter; implements `sfwriter.port.SfWriteOutcomeListener` for `RECON` writes; follows a completed backfill through the `platform.api.BackfillCompleted` application event.
- **Failure modes:** extraction fails → run `FAILED` with reason, no partial repairs; API budget low → run deferred.
- **Observability:** `recon_run_duration_seconds`, `recon_diffs{type}`, `recon_repairs_total{result}`.

### CMP-09 · ops-api (`ops`)
- **Purpose:** the only human interface to hub state (FR-31–39).
- **Responsibilities:** REST controllers for API-01–36; dry-run previews for recovery mutations (FR-44); input validation; role checks with `platform` security; idempotent mutations via `ops_command`; audit for every mutation; masking for viewers; rate limits per principal.
- **Data owned:** none.
- **Interfaces (T-6.3):** reads go through each module's `api` read interface (`PlatformReads`, `MessagingReads`, `QueueDepths`, `IngestReads`, `SyncReads`, `SagaReads`, `SfWriteReads`, `ReconReads`, `GovernorReads`), implemented in that module's `adapter.persistence` with `platform.api.SqlReader`; `ops.application.OpsReads` composes them and never reads a table.
- **Interfaces (T-6.2):** filter chain built from `ops.domain.OpsRoutes`; `OpsMutations` runs every mutation in TX-09 with `platform.api.OpsCommands` (ENT-19) and records rejections; `platform.api.RequestIdContext` puts the `Idempotency-Key` on every audit row the mutation writes.
- **Failure modes:** DB down → readiness fails, 503 problem responses.
- **Security:** [14](14-SECURITY-ARCHITECTURE.md) §3–5.
- **Observability:** `http_server_requests` (Micrometer), `ops_mutations_total{action,result}`.

### CMP-10 · salesforce connector (`salesforce`)
- **Purpose:** every byte to or from Salesforce goes through here.
- **Responsibilities:** OAuth 2.0 JWT bearer token provider (cached, refreshed on 401); Pub/Sub gRPC channel and Avro schema cache; REST query, Composite sObject Collections, Bulk API 2.0 clients; `Sforce-Call-Options: client=SyncBridge` on writes; `SfRateGovernor` wrapping every call with lane accounting; parsing `Sforce-Limit-Info`.
- **Data owned:** ENT-09.
- **Failure modes:** token endpoint down → callers back off; `INVALID_SESSION_ID` → one refresh then fail; limit exceeded → governor pause.
- **Security:** private key from SSM, never on disk in AWS; tokens never logged.
- **Observability:** `syncbridge.sf.api.calls{lane}`, `syncbridge.sf.token.mints{outcome}` (WF-16), `syncbridge.governor.remaining.share.percent` ([16 §3](16-OBSERVABILITY-AND-OPERATIONS.md)).

### CMP-11 · messaging (`messaging`)
- **Purpose:** reliable messaging primitives for all modules.
- **Responsibilities:** `InboxWriter`/`InboxClaimer` (dedup, head-of-group claims, status changes), `OutboxAppender`, `MessageFailureRecorder` (`REQUIRES_NEW`), `DlqIngestor`, `DlqReplayService`, SQS publisher/consumer adapters (Spring Cloud AWS).
- **Data owned:** ENT-01, ENT-12, ENT-13, ENT-14.
- **Failure modes:** failure recorder itself fails → log at ERROR with correlation ID; the original message stays in SQS for redelivery.
- **Observability:** `dlq_messages{status}`, `sqs_dlq_depth{queue}` (CloudWatch native).

### CMP-12 · mock-erp
- **Purpose:** a deliberately unreliable ERP with an honest, independent database (FR-41).
- **Responsibilities:** ERP REST contract ([12 §3](12-INTEGRATION-DESIGN.md#3-erp-integration-mock-erp-contract)); idempotency records; own outbox → `syncbridge-erp-events.fifo`; fault rules (including `COMMIT_THEN_DROP`); demo admin endpoints, including a silent edit that emits no event (ERPADM-08); export endpoints.
- **Data owned:** database `erp` (ERP-01–10).
- **Security:** bearer token for the hub; admin API only reachable on the private network/localhost.

### CMP-13 · Salesforce package
- **Purpose:** Salesforce-side metadata and Apex for the integration (FR-34, 39, 40).
- **Contents:** custom fields ([06 §7](06-FUNCTIONAL-SPECIFICATION.md#7-salesforce-visible-statuses)), `SB_Order_Submitted__e`, `SB_Integration_Setting__mdt`, `OpportunityTrigger` → `OpportunityTriggerHandler` → `OrderSubmissionPublisher`, permission sets, CDC entity selection (documented as a manual Setup step if not deployable in the org).
- **Failure modes:** publish failure (async after commit) → caught by reconciliation (Closed Won without saga).

### CMP-14 · Sync Monitor LWC
- **Purpose:** operator console inside Salesforce (FR-37).
- **Contents:** `syncMonitor` (tabs), `syncRecordStatus` (record page), Apex `SyncMonitorController` (`@AuraEnabled`, `with sharing`, callouts to `callout:SyncBridge_OpsApi`), External Credential with the JWT protocol and three named principals (admin, operator, viewer) granted through permission sets ([ADR-0010](adr/0010-ops-api-jwt-named-credential.md)).
- **Failure modes:** ops-api unreachable → friendly error with last-known timestamp; callout timeout 10 s (Apex limit is 120 s).
- **Implementation (T-6.5):** `salesforce/` ([README](../salesforce/README.md)). Shared pieces `syncPanel` (a list with role-filtered actions: dry run, reason, one `Idempotency-Key` per click, re-read) and `syncActionDialog`; `syncMonitor/tabs.js` maps each action to its route and least role. The controller refuses a route or role before the callout and offers `preview` only on the dry-run routes of docs/11 §2.10. The External Credential is in the repository since T-6.1 (17 Dec 2026), with a placeholder for the org ID; its `sub` claim is a formula over the custom permissions (ADR-0010 amendment).

### CMP-15 · AWS infrastructure and CMP-16 · CI/CD
Specified in [19](19-INFRASTRUCTURE-AND-DEPLOYMENT.md) and [ADR-0013](adr/0013-aws-deployment-topology.md), [ADR-0020](adr/0020-ci-cd-github-oidc.md).

## 8. Data flow

### 8.1 Order flow (Salesforce → ERP → Salesforce)

```mermaid
flowchart LR
    A["Opportunity Closed Won"] --> B["Apex publishes<br/>SB_Order_Submitted__e"]
    B --> C["listener: inbox + checkpoint<br/>(1 txn)"]
    C --> D["inbox processor: start saga +<br/>outbox EnsureCustomer (1 txn)"]
    D --> E["relay → SQS commands FIFO<br/>group order:&lt;oppId&gt;"]
    E --> F["erp-adapter → ERP<br/>Idempotency-Key = command id"]
    F --> G["outcome: saga step result +<br/>next command (1 txn)"]
    G --> E
    G --> H["after CONFIRM: sf_write_request<br/>(write-back)"]
    H --> I["sf-writer → Composite upsert"]
    I --> J["Opportunity SYNCED"]
```

### 8.2 Shared and master data

```mermaid
flowchart LR
    SFA["Account address (CDC)"] --> IN1["inbox"] --> SC["sync-core:<br/>echo? stale? conflict?"]
    ERPE["ERP events: address, product,<br/>price, order status"] --> Q["SQS events FIFO"] --> IN2["inbox"] --> SC
    SC -->|"ERP is target"| OB["outbox → SQS → ERP"]
    SC -->|"Salesforce is target"| WR["sf_write_request → sf-writer → Salesforce"]
    SC -->|"concurrent edit"| CC["conflict_case → review queue"]
```

## 9. Integration architecture

All external interaction patterns, contracts, timeouts and failure handling are in [12](12-INTEGRATION-DESIGN.md). Summary:

| Boundary | Direction | Protocol | Delivery | Identity of a message |
|---|---|---|---|---|
| Salesforce events | SF → hub | Pub/Sub API (gRPC, HTTP/2, Avro) | At least once, replayable 72 h | `event.id` (EventUuid), replay ID for position |
| Salesforce writes | hub → SF | REST Composite / Bulk API 2.0 | Request/response; upsert by External ID is idempotent | (sObject, External ID) |
| ERP commands | hub → ERP | SQS FIFO + HTTPS | At least once; ERP idempotent by key | Outbox ID = SQS dedup ID = `Idempotency-Key` |
| ERP events | ERP → hub | SQS FIFO | At least once; duplicates and reordering possible (chaos) | ERP `eventId`; per-entity `version` |
| Console | SF → hub | HTTPS + signed JWT (Named Credential) | Request/response | `Idempotency-Key` per action |

## 10. Frontend architecture (Salesforce LWC)

```mermaid
flowchart LR
    U["User in Lightning Experience"] --> PG["Lightning app page<br/>'SyncBridge Console'"]
    PG --> SM["c-sync-monitor<br/>(tabs, state, polling 15 s)"]
    SM --> CH["child components:<br/>overview, records, sagas,<br/>dlq, conflicts, recon"]
    SM -->|"imperative Apex"| CTRL["SyncMonitorController<br/>@AuraEnabled, with sharing"]
    CTRL -->|"HTTP callout<br/>callout:SyncBridge_OpsApi"| NC["Named Credential +<br/>External Credential (JWT)"]
    NC -->|"HTTPS"| OPS["ops-api /api/v1"]
    RP["Record page:<br/>c-sync-record-status"] --> CTRL
```

The LWC holds no business logic: it renders what the ops-api returns and decides nothing. Permission checks happen twice: Apex checks the user's custom permission (`SyncBridge_Operator`) before a mutating callout; the ops-api checks the JWT role regardless ([14 §4](14-SECURITY-ARCHITECTURE.md)).

## 11. Infrastructure and deployment views

Two topologies share one design ([ADR-0013](adr/0013-aws-deployment-topology.md), detail in [19](19-INFRASTRUCTURE-AND-DEPLOYMENT.md)):

```mermaid
flowchart TB
    subgraph LOW["Topology A · low-cost demo (default)"]
        EC2["EC2 t4g.small, Elastic IP<br/>Docker Compose: caddy (TLS) → hub(all),<br/>mock-erp"]
        RDSA[("RDS PostgreSQL db.t4g.micro<br/>single-AZ: syncbridge + erp")]
        EC2 --> RDSA
    end
    subgraph PRODSHAPE["Topology B · production-shaped (documented, deployable on demand)"]
        ALB["ALB + ACM certificate"] --> ECSOPS["ECS Fargate: ops-api tasks"]
        ECSW["ECS Fargate: listener, consumer,<br/>relay, writer, reconciler tasks"]
        ECSE["ECS Fargate: mock-erp (Service Connect)"]
        RDSB[("RDS PostgreSQL Multi-AZ<br/>(documented, not deployed)")]
        ECSOPS --> RDSB
        ECSW --> RDSB
        ECSE --> RDSB
    end
    SQS[["SQS FIFO queues + DLQs"]]
    EC2 --> SQS
    ECSW --> SQS
    ECSE --> SQS
```

## 12. Security trust boundaries

```mermaid
flowchart LR
    subgraph TB1["Trust zone: Salesforce org"]
        SFU["Users (Salesforce auth + MFA)"]
        SFP["Platform, Apex, LWC"]
    end
    subgraph TB2["Trust zone: public internet"]
        NET(("HTTPS / gRPC over TLS"))
    end
    subgraph TB3["Trust zone: AWS account (VPC)"]
        EDGE["TLS edge (Caddy or ALB)<br/>only :443 open"]
        HUBZ["hub roles"]
        ERPZ["mock-erp (no public port)"]
        DBZ[("RDS, private subnet,<br/>SG: hub + erp only")]
        AWSS["SQS, SSM, CloudWatch<br/>(IAM task/instance role)"]
    end
    SFP -->|"JWT signed by Salesforce cert"| NET --> EDGE --> HUBZ
    HUBZ -->|"OAuth JWT bearer (hub private key)"| NET --> SFP
    HUBZ --> DBZ
    ERPZ --> DBZ
    HUBZ --> AWSS
    ERPZ --> AWSS
    HUBZ -->|"bearer token, private network"| ERPZ
```

Boundary controls and threats are in [14](14-SECURITY-ARCHITECTURE.md).

## 13. Decisions behind this architecture

ADR-0001 (modular hub), 0002 (outbox), 0003 (SQS FIFO), 0004 (orchestrated saga), 0005 (PostgreSQL), 0007 (two-phase inbox), 0008 (platform-event order intake), 0011 (governor), 0013 (deployment), 0018 (ArchUnit). Index: [08](08-ARCHITECTURE-DECISION-RECORDS.md).
