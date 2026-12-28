# 24 · Glossary

**Status:** v0.1.1 · 14 Dec 2026
**Owner role:** Technical writer (any contributor) · **Source of truth for:** the meaning of SyncBridge terms, abbreviations and ID prefixes
**Related:** [00 index](00-MASTER-DOCUMENTATION-INDEX.md)

A term defined here is used with this meaning everywhere in the package. If a document needs a different meaning, it uses a different word. New terms are added in the same commit that first uses them.

## 1. Terms

| Term | Meaning in SyncBridge | Defined / used in |
|---|---|---|
| **Aggregate key** | The key that groups the commands which must stay in order: `order:<sfOpportunityId>` for the order saga, `customer:<sfAccountId>` for address updates. Used as the SQS FIFO `MessageGroupId` | [ADR-0003](adr/0003-sqs-fifo-messaging.md), [12 §4](12-INTEGRATION-DESIGN.md#4-queue-and-message-contracts) |
| **API governor** | The component that paces every Salesforce API call so SyncBridge stays within its share of the org's daily allocation, using a PostgreSQL token bucket with lanes and floors | [ADR-0011](adr/0011-api-governor-postgres-token-bucket.md), FR-26 |
| **At-least-once delivery** | A message may arrive more than once but is never lost while it is retained. Pub/Sub API, SQS and the ERP events all behave this way; SyncBridge makes the *effects* happen once | NFR-01 |
| **Audit event** | An append-only row in `platform.audit_event` for every ops mutation, every automatic repair and system events such as `ERP_CIRCUIT_STATE_CHANGED` | ENT-18, FR-36 |
| **Backfill** | Re-reading records from Salesforce by query (REST or Bulk API 2.0) to cover a period the event stream cannot replay | WF-09, FR-04 |
| **Business key** | A natural identity used to reject a second, differently-identified copy of the same business fact (for orders: the Opportunity ID). Gives status `DUPLICATE_BUSINESS_KEY` | FR-16, BR-01 |
| **Change Data Capture (CDC)** | Salesforce change events (`AccountChangeEvent`, `OpportunityChangeEvent`) delivered through the Pub/Sub API with a header naming the changed fields, the committing user (`commitUser`) and the commit time | MSG-20, MSG-21 |
| **Checkpoint** | The last replay ID per channel that is safely stored in the inbox. Saved in the same transaction as the inbox rows, never before | ENT-02, WF-01 |
| **Circuit breaker** | Resilience4j state machine (CLOSED, OPEN, HALF_OPEN) around ERP calls. When OPEN, consumers stop polling the command queue | FR-22, [12 §3](12-INTEGRATION-DESIGN.md#3-erp-integration-mock-erp-contract) |
| **Claim** | Taking ownership of a row for processing with `SELECT … FOR UPDATE SKIP LOCKED`, recording a lease expiry so a crashed worker's claim lapses | [13 §2](13-BUSINESS-LOGIC-AND-WORKFLOWS.md#2-concurrency-rules-and-lock-hierarchy) |
| **Coalescing** | Merging several pending Salesforce writes to the same record into one request before it is sent | FR-27, ENT-08 |
| **Command ID** | The stable identity of one logical ERP command (`outbox_event.command_id`), sent as the ERP `Idempotency-Key`. A DLQ replay reuses it, so a replay never creates a second effect | ENT-12, FR-21 |
| **Compensation** | A step that undoes an earlier saga step (C3 RELEASE_STOCK, C2 CANCEL_ORDER) or reports the failure (C0 WRITE_BACK_FAILURE). Only allowed before the pivot | [ADR-0004](adr/0004-orchestrated-saga.md), FR-18 |
| **Conflict case** | A record in `sync.conflict_case` opened when both systems changed the same field group concurrently, or when an order changes in a way v1 does not support | ENT-07, FR-13 |
| **Correlation ID** | A UUID minted in Apex (order flow) or at ingestion (other flows) and carried through every row, message, log line and Salesforce write of one business flow | FR-35 |
| **Dead-letter queue (DLQ)** | The SQS queue that receives a message after permanent failure or too many receives. The hub copies each into `dlq_message` for inspection, replay or discard | QUE-02, QUE-04, ENT-14 |
| **Deduplication ID** | The SQS FIFO `MessageDeduplicationId`: `outbox_event.id` for commands, the ERP `eventId` for events. Covers a 5-minute window only, which is why the inbox and idempotency records exist | ADR-0003 |
| **Developer Edition (DE)** | The free Salesforce org the project is built against, with small allocations and 5 MB of data storage; not for production use | [ASM-02](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md#asm-02), [ASM-12](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md#asm-12) |
| **Drift** | A difference between Salesforce and the ERP for a field both should agree on, found by reconciliation and stored as a reconciliation diff | ENT-16, FR-28 |
| **Dry run** | A recovery call with `?dryRun=true`: it reports what the action would do, whether it is allowed and its duplicate risk, and changes nothing | FR-44, [11 §2.10](11-API-SPECIFICATION.md#210-dry-run-previews) |
| **Echo** | A CDC event caused by the hub's own Salesforce write. Recognised by `commitUser` plus matching field-group hashes, recorded as status `ECHO` and not processed further | FR-05 |
| **Effectively-once** | Each business effect (an ERP order, a reservation, a Salesforce update) happens once, even though messages are delivered at least once | NFR-01 |
| **ElasticMQ** | An SQS-compatible message server used in tests and local development in place of AWS SQS | [ADR-0015](adr/0015-test-infrastructure.md) |
| **Epoch (fencing token)** | A number that increases each time a lease changes owner. Writes made under an old epoch are rejected, so a paused former leader cannot overwrite a checkpoint | ENT-03, WF-15 |
| **External Client App (ECA)** | The current Salesforce app type for OAuth clients; "SyncBridge Hub" is the ECA the hub uses for the JWT bearer flow | [ADR-0009](adr/0009-salesforce-jwt-bearer-auth.md) |
| **External Credential / Named Credential** | Salesforce objects that hold authentication for callouts. `SyncBridge_OpsApi_Cred` (JWT protocol) and the Named Credential `SyncBridge_OpsApi` let the LWC's Apex controller call the ops-api | [ADR-0010](adr/0010-ops-api-jwt-named-credential.md) |
| **External ID** | A Salesforce field marked as an external identifier, used to upsert without knowing the Salesforce record ID (e.g. `Product2.SB_ERP_Product_Id__c`) | FR-25, [12 §2](12-INTEGRATION-DESIGN.md#2-salesforce-integration) |
| **Field group** | A set of fields that change and resolve together (e.g. `account.shipping_address`). A single field is a one-element group | [ADR-0012](adr/0012-field-group-conflict-policies.md) |
| **Field policy** | The conflict strategy for one field group: `SOURCE_OF_TRUTH`, `LAST_WRITER_WINS` or `MANUAL_REVIEW` | ENT-06, FR-12 |
| **Flow** | A pausable unit of hub work: inbox-processing, order-saga, erp-dispatch, erp-event-intake, sf-write, reconciliation-repair, backfill. Pub/Sub ingestion itself is never paused through the API | [06 §5](06-FUNCTIONAL-SPECIFICATION.md#5-flows-and-kill-switches), ENT-17 |
| **Head of key / head of group** | The oldest unfinished row for one record (inbox) or one aggregate key (outbox). Only the head may be claimed, which preserves per-record order | [ADR-0007](adr/0007-two-phase-inbox.md) |
| **Idempotency-Key** | An HTTP header carrying a UUID. The mock ERP stores the response per key for 30 days; the ops-api stores it per mutation (`ops_command`) | ERP-08, ENT-19 |
| **Inbox** | The table `messaging.inbox_event` where every incoming event is stored once, keyed by source and event ID, before any processing (two-phase: receive, then apply) | ENT-01, [ADR-0007](adr/0007-two-phase-inbox.md) |
| **In-flight** | A record with an unfinished saga, unpublished outbox row or pending Salesforce write. Reconciliation skips in-flight records to avoid false drift | FR-29 |
| **Integration user** | The dedicated Salesforce user the hub acts as, with the least-privilege permission set `SyncBridge_Integration` | [14 §2](14-SECURITY-ARCHITECTURE.md#2-salesforce-authentication-and-the-integration-user) |
| **JWT bearer flow** | OAuth 2.0 grant in which the hub signs a short JWT with its private key and exchanges it for an access token; no password or refresh token is stored | ADR-0009, WF-16 |
| **Kill switch** | A control that stops one flow: the Custom Metadata flag `Order_Events_Enabled__c` in Salesforce, or a hub flow paused through API-20 | FR-33, FR-34 |
| **Lane** | A governor budget class: LIVE (user-visible changes), REPAIR (reconciliation repairs), BACKFILL (bulk recovery), refilled 60 / 25 / 15 % | ENT-09 |
| **Last-writer-wins (LWW)** | Conflict strategy where the later change wins, unless the two changes are within the skew tolerance (2 s), in which case the case goes to manual review | BR-08 |
| **Lease** | A time-limited ownership row in `platform.leader_lease` (e.g. `listener`, `retention`) that makes one process the single active worker for a job | ENT-03, WF-15 |
| **Mock ERP** | The separate Spring Boot application and database that stands in for a real ERP, with fault rules for chaos tests | CMP-12, FR-41 |
| **Named principal** | An External Credential principal shared by everyone granted it through a permission set: `sb_admin`, `sb_operator`, `sb_viewer` | ADR-0010 |
| **Ordering-terminal status** | An inbox status after which the next event for the same key may proceed: `PROCESSED`, `STALE`, `ECHO`, `DUPLICATE_BUSINESS_KEY`, `SKIPPED`. `QUARANTINED` is not terminal and blocks its key | ADR-0007 |
| **Outbox** | The table `messaging.outbox_event` where commands are written in the same transaction as the state change; the relay publishes them to SQS afterwards | ENT-12, [ADR-0002](adr/0002-transactional-outbox.md) |
| **Pivot step** | S4 CONFIRM_ORDER. Before it, a failing saga compensates; after it, the saga only moves forward | ADR-0004 |
| **Platform event** | A Salesforce publish/subscribe message. `SB_Order_Submitted__e` carries the order snapshot from Apex | MSG-22, [ADR-0008](adr/0008-order-intake-platform-event.md) |
| **Poison message** | A message that can never succeed (malformed, permanent ERP error). It is dead-lettered at once so its FIFO group is not blocked | FC-23 |
| **Post-repair verification** | Re-reading both systems after a reconciliation repair succeeds; the diff is `REPAIRED` only if the field-group hashes now match | FR-45, WF-11 |
| **Pub/Sub API** | Salesforce's gRPC API for subscribing to CDC and platform events with replay IDs and flow control | INT-01 |
| **Quarantine** | Inbox status for an event that failed validation; it keeps its key blocked until an operator retries or skips it | FR-06 |
| **Reconciliation** | The scheduled (daily 21:00 UTC) or on-demand comparison of Salesforce and the ERP, producing a drift report and optional repairs | WF-11, FR-28 |
| **Relay** | The role that reads unpublished outbox rows in group order and sends them to SQS | CMP-05, WF-05 |
| **Replay ID** | The opaque position of an event in a Salesforce channel; subscribing with a stored replay ID resumes after it | WF-01 |
| **Replay window** | The 72 hours for which Salesforce retains events. Beyond it the hub must backfill | FR-04, UC-10 |
| **Repair** | An action that makes the two systems agree again: resync from the source of truth, start a missing saga, or apply a diff's expected value | FR-30, FR-38 |
| **Role (runtime)** | A Spring profile that switches on one set of hub components: `listener`, `consumer`, `relay`, `writer`, `reconciler`, `ops-api`; `all` runs everything in one process | [07 §6](07-SYSTEM-ARCHITECTURE.md#6-runtime-roles) |
| **Role (ops)** | An ops-api authority: `SB_VIEWER`, `SB_OPERATOR`, `SB_ADMIN` | [05 §3](05-PRODUCT-REQUIREMENTS.md#3-actors-roles-and-permissions) |
| **Saga** | The persisted, orchestrated sequence of steps for one order (S1–S5) with compensations, stored in `saga_instance` and `saga_step_log` | ENT-10, ENT-11 |
| **Share (governor share)** | The percentage of the org's daily API allocation SyncBridge may use (default 50%, admin-changeable through API-35) | FR-26 |
| **Slice** | A vertical, end-to-end increment of the build (S0–S7), each ending at a milestone | [20 §2](20-IMPLEMENTATION-ROADMAP.md#2-slices-milestones-and-budget) |
| **Snapshot (order snapshot)** | The JSON in the platform event holding the Opportunity, Account address and line items at the moment of Closed Won | [12 §4](12-INTEGRATION-DESIGN.md#4-queue-and-message-contracts) |
| **Source of truth** | The system that owns a field group. Under `SOURCE_OF_TRUTH`, changes from the other side are overwritten by repair | BR-07 |
| **Stale event** | An event older than the state already applied (lower version or lower status rank). Recorded as `STALE`, not applied | FR-10, BR-10 |
| **Sync Passport (record timeline)** | The full life of one business record across Salesforce, the hub and the ERP, with attempts and duplicates blocked (API-36). Name taken from the planning reference | FR-43 |
| **Sync record** | The mapping between a Salesforce record ID and an ERP ID, with the last synced hashes per field group used for echo and three-way comparison | ENT-05, FR-09 |
| **Three-way comparison** | Comparing Salesforce's value, the ERP's value and the last synced value (the base) to tell a one-sided change from a conflict | FR-12 |
| **Token bucket** | A rate-limit model: a budget refills at a steady rate up to a capacity; each call takes one token | ADR-0011 |
| **Topology A / B** | A: one EC2 instance with Docker Compose and Caddy, plus RDS (deployed). B: ECS Fargate behind an ALB (documented, not deployed) | [ADR-0013](adr/0013-aws-deployment-topology.md) |
| **Transformer** | A class that turns a source event into canonical form and canonical form into a target request; registered per entity and direction | FR-08, [12 §5](12-INTEGRATION-DESIGN.md#5-canonical-model-and-transformers) |
| **Visibility timeout** | The time an SQS message stays hidden after a receive. Retried commands use growing timeouts as back-off | QUE-01 |
| **Worked example** | The Northwind Traders order used in every document: 10 × `SKU-PUMP-100` at ₹12,500.00 and 4 × `SKU-VALVE-020` at ₹1,800.00 = ₹1,32,200.00 (13,220,000 paise) → ERP order `SO-000123` | [06 §1](06-FUNCTIONAL-SPECIFICATION.md#1-worked-example-used-throughout) |

## 2. Abbreviations

| Abbreviation | Expansion |
|---|---|
| ACM | AWS Certificate Manager |
| ADR | Architecture Decision Record |
| ALB | Application Load Balancer |
| AZ | Availability Zone |
| CDC | Change Data Capture |
| CMDT | Custom Metadata Type (Salesforce) |
| DE | Developer Edition (Salesforce) |
| DLQ | Dead-letter queue |
| ECA | External Client App (Salesforce) |
| ECR / ECS | Elastic Container Registry / Elastic Container Service (AWS) |
| ERP | Enterprise resource planning system |
| FIFO | First in, first out (SQS queue type) |
| FMEA | Failure mode and effects analysis |
| gRPC | Remote procedure call framework over HTTP/2, used by the Pub/Sub API |
| IST | India Standard Time (UTC+05:30) |
| JWT | JSON Web Token |
| LWC | Lightning Web Components |
| LWW | Last-writer-wins |
| OIDC | OpenID Connect (GitHub Actions to AWS without static keys) |
| PE | Platform event |
| PII | Personally identifiable information |
| RDS | Relational Database Service (AWS) |
| RPO / RTO | Recovery point objective / recovery time objective |
| SLO | Service level objective |
| SNS / SQS / SSM | Simple Notification Service / Simple Queue Service / Systems Manager (Parameter Store) |
| STRIDE | Spoofing, Tampering, Repudiation, Information disclosure, Denial of service, Elevation of privilege |

## 3. ID prefixes

Every ID is defined in exactly one place. Other documents link to it and never redefine it.

| Prefix | Meaning | Range at v0.1.0 | Defined in |
|---|---|---|---|
| ADR- | Architecture decision | 0001–0020 | [08](08-ARCHITECTURE-DECISION-RECORDS.md), `adr/` |
| ALR- | Alarm | 01–20 | [16 §6](16-OBSERVABILITY-AND-OPERATIONS.md#6-alerting) |
| API- / MGMT- | ops-api endpoint / management endpoint | 01–35 / 01–03 | [11 §3](11-API-SPECIFICATION.md#3-api-inventory) |
| ASM- | Assumption | 01–28 | [22 §3](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md#3-assumptions-register) |
| BR- | Business rule | 01–12 | [06 §6](06-FUNCTIONAL-SPECIFICATION.md#6-business-rules) |
| CMP- | Component | 01–16 | [07 §7](07-SYSTEM-ARCHITECTURE.md#7-component-specifications) |
| CR- / lock level | Concurrency rule / lock level | 01–10 / 1–12 | [13 §2](13-BUSINESS-LOGIC-AND-WORKFLOWS.md#2-concurrency-rules-and-lock-hierarchy) |
| DEV- | Deviation from the brief | 01–09 | [22 §5](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md#5-deviations-from-the-brief-and-choices-within-its-options) |
| E | Epic (feature group) | 1–10 | [20 §3](20-IMPLEMENTATION-ROADMAP.md#3-epics) |
| ENT- / ERP- | Hub entity / mock ERP entity | 01–19 / 01–10 | [10 §4–§5](10-DATABASE-DESIGN.md#4-hub-entity-specifications) |
| ERPAPI- / ERPADM- | Mock ERP endpoint / admin endpoint | 01–14 / 01–07 | [12 §3](12-INTEGRATION-DESIGN.md#3-erp-integration-mock-erp-contract) |
| FC- | Failure case | 01–32 | [17 §4](17-TESTING-STRATEGY.md#4-failure-catalogue-and-proving-tests) |
| FM- | Failure mode (FMEA) | 01–14 | [15 §6](15-SCALABILITY-AND-RELIABILITY.md#6-failure-mode-and-effects-analysis) |
| FR- / NFR- | Functional / non-functional requirement | 01–42 / 01–19 | [05](05-PRODUCT-REQUIREMENTS.md) |
| INT- | External integration | 01–12 | [12 §1](12-INTEGRATION-DESIGN.md#1-integration-landscape) |
| INV- / RC- / TX- | Invariant / race condition / transaction boundary | 01–11 / 01–13 / 01–13 | [10 §9–§10](10-DATABASE-DESIGN.md#10-consistency-rules-and-race-conditions) |
| LIM- / TO- | Known limitation / trade-off | 01–17 / 01–10 | [21 §4](21-RISK-REGISTER-AND-FUTURE-ROADMAP.md#4-known-limitations-and-deliberate-trade-offs) |
| M | Milestone | 0–5 | [20 §2](20-IMPLEMENTATION-ROADMAP.md#2-slices-milestones-and-budget) |
| MSG- / QUE- | Message type / queue | 01–07, 10–13, 20–22 / 01–04 | [12 §4](12-INTEGRATION-DESIGN.md#4-queue-and-message-contracts) |
| NT- | Non-functional test | 01–08 | [17 §6](17-TESTING-STRATEGY.md#6-non-functional-tests) |
| OQ- | Open question | 01–19 | [22 §4](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md#4-open-questions) |
| RB- | Runbook | 01–15 | [16 §7](16-OBSERVABILITY-AND-OPERATIONS.md#7-runbooks) |
| RSK- | Risk | 01–23 | [21 §2](21-RISK-REGISTER-AND-FUTURE-ROADMAP.md#2-risk-register) |
| S | Slice | 0–7 | [20 §2](20-IMPLEMENTATION-ROADMAP.md#2-slices-milestones-and-budget) |
| S1–S5 / C0, C2, C3 | Saga step / compensation | — | [ADR-0004](adr/0004-orchestrated-saga.md) |
| SEC-A | Accepted security risk | 1–4 | [14 §13](14-SECURITY-ARCHITECTURE.md#13-accepted-risks) |
| SLO- | Service level objective | 01–06 | [15 §5](15-SCALABILITY-AND-RELIABILITY.md#5-service-level-objectives-proposed-measured-from-slice-s7) |
| T- | Task | 1.1–7.6 | [20 §4](20-IMPLEMENTATION-ROADMAP.md#4-tasks) |
| THR- | Threat (STRIDE) | 01–24 | [14 §11](14-SECURITY-ARCHITECTURE.md#11-stride-threat-model) |
| TS- | Test (functional 001–026, failure proofs 101–132) | 001–026, 101–132 | [17 §4–§5](17-TESTING-STRATEGY.md#5-functional-scenario-tests-by-slice) |
| UC- | Use case | 01–16 | [06 §2](06-FUNCTIONAL-SPECIFICATION.md#2-use-case-catalogue) |
| WF- | Workflow | 01–17 | [13 §1](13-BUSINESS-LOGIC-AND-WORKFLOWS.md#1-workflow-catalogue) |
| CFR-, CNFR-, SCR-, CUC-, SIM-, SCN-, CCMP-, CAPI-, CEVT-, CHG-, CTHR-, CTS-, CRB-, CT-, CRSK-, CASM-, COQ- | Mock ERP, Hub and Playground design IDs (Proposed package, 17 Dec 2026; slices CS0–CS6 and milestones CM0–CM6 too). Console IDs never reuse a hub prefix | listed per prefix in C00 §3 | [C00 §3](console/C00-CONSOLE-INDEX.md#3-console-id-prefixes) |
