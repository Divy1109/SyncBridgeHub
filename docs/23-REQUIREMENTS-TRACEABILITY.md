# 23 · Requirements Traceability

**Status:** v0.1.2 · 17 Dec 2026
**Owner role:** Principal architect with the QA architect · **Source of truth for:** the chain from each requirement to its feature, components, workflows, interfaces, data, tests and tasks; coverage results and the gaps found while building the matrix
**Related:** [05 requirements](05-PRODUCT-REQUIREMENTS.md) · [07 components](07-SYSTEM-ARCHITECTURE.md) · [13 workflows](13-BUSINESS-LOGIC-AND-WORKFLOWS.md) · [11 API](11-API-SPECIFICATION.md) · [12 integration](12-INTEGRATION-DESIGN.md) · [10 database](10-DATABASE-DESIGN.md) · [17 tests](17-TESTING-STRATEGY.md) · [20 tasks](20-IMPLEMENTATION-ROADMAP.md)

[C02](console/C02-CONSOLE-REQUIREMENTS.md) and [C08](console/C08-CONSOLE-TESTING.md) trace console requirements and fixture checks separately. The synthetic web exercises do not change hub FR, TS or FC coverage.

## 1. How to read the matrix

The chain is **Requirement → Feature (epic) → Components → Workflows → Interfaces (APIs, messages, external integrations) → Entities → Tests → Tasks**. Each column uses IDs defined in exactly one document:

| Link | IDs | Defined in |
|---|---|---|
| Requirement | FR-01–FR-45, NFR-01–NFR-19, BR-01–BR-12, UC-01–UC-16 | [05](05-PRODUCT-REQUIREMENTS.md), [06](06-FUNCTIONAL-SPECIFICATION.md) |
| Feature | Epics E1–E10 | [20 §3](20-IMPLEMENTATION-ROADMAP.md) |
| Component | CMP-01–CMP-16 | [07 §7](07-SYSTEM-ARCHITECTURE.md#7-component-specifications) |
| Workflow | WF-01–WF-17 | [13 §5](13-BUSINESS-LOGIC-AND-WORKFLOWS.md) |
| Interface | API-01–API-36, MGMT-01–03 (ops-api); MSG-01–MSG-22, QUE-01–04, ERPAPI-01–14, ERPADM-01–08, INT-01–12 | [11](11-API-SPECIFICATION.md), [12](12-INTEGRATION-DESIGN.md) |
| Entity | ENT-01–ENT-20 (hub), ERP-01–ERP-10 (mock ERP) | [10](10-DATABASE-DESIGN.md) |
| Test | TS-001–TS-029 (functional), TS-101–TS-135 (failure proofs for FC-01–FC-35), NT-01–NT-08 (non-functional) | [17](17-TESTING-STRATEGY.md) |
| Task | T-1.1–T-7.6 | [20](20-IMPLEMENTATION-ROADMAP.md) |

"—" means the link does not apply, and the reason is given in §5. Priorities: **M-MVP** must ship at M1; **M** must ship by M5; **S** should ship.

```mermaid
flowchart LR
    FR["FR-17 Saga forward steps"] --> E["E3 Order saga"]
    E --> C["CMP-04 saga orchestrator"]
    C --> W["WF-03 Order saga forward"]
    W --> I["MSG-01–04 · ERPAPI-01, 04, 07, 08"]
    I --> D["ENT-10, ENT-11, ENT-12"]
    D --> T["TS-001 · TS-101"]
    T --> K["T-3.6"]
```

## 2. Functional requirements

| FR | Pri. | Feature | Components | Workflows | Interfaces | Entities | Tests | Tasks |
|---|---|---|---|---|---|---|---|---|
| FR-01 Subscribe to change streams | M-MVP | E2 | CMP-02, CMP-10, CMP-13 | WF-01, WF-16 | INT-01, INT-04, MSG-20–22 | ENT-02 | TS-001, TS-118, NT-01 | T-2.1, T-2.3, T-2.4 |
| FR-02 Inbox write and checkpoint | M-MVP | E2 | CMP-02, CMP-11 | WF-01 | MSG-20–22, API-08 | ENT-01, ENT-02 | TS-103, TS-107 | T-2.5 |
| FR-03 Resume and reconnect | M-MVP | E2 | CMP-02, CMP-10 | WF-01, WF-16 | INT-01, API-02 | ENT-02 | TS-103, TS-112 | T-2.4, T-2.5 |
| FR-04 Gap detection and backfill | M | E7 | CMP-02, CMP-10 | WF-09 | INT-02, INT-03, API-03, API-04 | ENT-04, ENT-01 | TS-111 | T-5.5 |
| FR-05 Echo suppression | M-MVP | E2 | CMP-03, CMP-07 | WF-02, WF-08 | MSG-20, MSG-21 | ENT-01, ENT-05, ENT-08 | TS-127 | T-3.2 |
| FR-06 Validation and quarantine | M | E2 | CMP-03 | WF-02 | API-08, API-09 | ENT-01, ENT-13 | TS-023 | T-3.1, T-3.2 |
| FR-07 Single active subscriber | S | E2 | CMP-01, CMP-02 | WF-15 | — | ENT-03, ENT-02 | TS-121 | T-1.4, T-2.5 |
| FR-08 Canonical model and transformers | M-MVP | E6 | CMP-03 | WF-02 | MSG-01–07 | — | TS-001; unit and jqwik money properties (T-3.1) | T-3.1 |
| FR-09 Sync record mapping | M-MVP | E6 | CMP-03 | WF-02 | API-05, API-06 | ENT-05 | TS-001, TS-009 | T-3.2 |
| FR-10 Per-record ordering, stale discard | M-MVP | E6 | CMP-03 | WF-02, WF-07 | MSG-10–13 | ENT-01, ENT-05 | TS-007, TS-008, TS-109 | T-3.2, T-5.4 |
| FR-11 Shipping address both ways | M | E6 | CMP-03, CMP-06, CMP-07 | WF-02, WF-07, WF-10 | MSG-07, MSG-11, MSG-20, ERPAPI-03 | ENT-05, ENT-06 | TS-005, TS-006 | T-5.1, T-5.2 |
| FR-12 Field-group conflict policies | M | E6 | CMP-03 | WF-10 | API-24, API-25 | ENT-06, ENT-07 | TS-019, TS-120, TS-131 | T-5.1 |
| FR-13 Manual review queue | M | E6 | CMP-03, CMP-09 | WF-10 | API-21–23 | ENT-07 | TS-120 | T-5.1 |
| FR-14 Product and price master to Salesforce | M | E6 | CMP-06, CMP-07 | WF-07, WF-08 | MSG-12, MSG-13, ERPAPI-11, ERPAPI-12, INT-02 | ENT-05, ENT-08 | TS-004 | T-5.3 |
| FR-15 Fulfilment status to Salesforce | M | E6 | CMP-06, CMP-07 | WF-07, WF-08 | MSG-10, ERPADM-04 | ENT-01, ENT-05, ENT-08 | TS-003 | T-5.3 |
| FR-16 One saga per Closed Won | M-MVP | E3 | CMP-03, CMP-04, CMP-13 | WF-02, WF-03 | MSG-22 | ENT-01, ENT-10 | TS-001, TS-108 | T-3.6 |
| FR-17 Saga forward steps | M-MVP | E3 | CMP-04 | WF-03 | MSG-01–04, ERPAPI-01, 04, 07, 08 | ENT-10, ENT-11, ENT-12 | TS-001, TS-101 | T-3.6 |
| FR-18 Compensation before the pivot | M | E3 | CMP-04 | WF-04 | MSG-05, MSG-06, ERPAPI-09, ERPAPI-10, API-14 | ENT-10, ENT-11 | TS-119, TS-134 | T-4.2 |
| FR-19 Stuck saga and operator actions | M | E3 | CMP-04, CMP-09 | WF-14 | API-11–14 | ENT-10, ENT-11 | TS-126 | T-4.3 |
| FR-20 Outbox and relay | M-MVP | E4 | CMP-05, CMP-11 | WF-05 | QUE-01, MSG-01–07 | ENT-12 | TS-102, TS-113, TS-122 | T-3.3 |
| FR-21 Idempotent consumers | M-MVP | E4 | CMP-06, CMP-12 | WF-06 | QUE-01, ERPAPI (Idempotency-Key) | ENT-11, ERP-08 | TS-102, TS-129, TS-133 | T-3.5, T-4.1 |
| FR-22 ERP call resilience | M | E4 | CMP-06 | WF-06 | INT-06 | ENT-13, ENT-18 | TS-104, TS-105, TS-106, TS-124 | T-4.1 |
| FR-23 DLQ, quarantine and replay | M | E4 | CMP-11, CMP-09 | WF-12 | QUE-02, QUE-04, API-15–18 | ENT-13, ENT-14, ENT-12 | TS-123, TS-124, TS-129 | T-4.4 |
| FR-24 ERP event intake | M | E4 | CMP-06 | WF-07 | QUE-03, MSG-10–13 | ENT-01 | TS-109, TS-110 | T-5.3 |
| FR-25 Batched upserts by External ID | M-MVP | E5 | CMP-07, CMP-10 | WF-08 | INT-02 | ENT-08 | TS-010, TS-116, TS-117 | T-3.7, T-4.5 |
| FR-26 API governor | M | E5 | CMP-10 | WF-08 | API-32, API-35 | ENT-09 | TS-115, NT-05 | T-4.5 |
| FR-27 Write coalescing | S | E5 | CMP-07 | WF-08 | — | ENT-08 | TS-011 | T-4.5 |
| FR-28 Reconciliation and drift report | M | E7 | CMP-08 | WF-11 | API-26–29, INT-02, INT-03, ERPAPI-11–14 | ENT-15, ENT-16 | TS-012, TS-135 | T-5.6 |
| FR-29 In-flight exclusion | M | E7 | CMP-08 | WF-11 | — | ENT-10, ENT-12, ENT-08, ENT-16 | TS-128 | T-5.6 |
| FR-30 Repair | M | E7 | CMP-08 | WF-11 | API-30, API-31 | ENT-16, ENT-12, ENT-08 | TS-012, TS-029 | T-5.6 |
| FR-31 Secured ops-api | M | E8 | CMP-09, CMP-14 | — | API-01–36, INT-05 | ENT-19, ENT-18 | TS-016, TS-017, TS-018 | T-6.1, T-6.2 |
| FR-32 Status overview | M | E8 | CMP-09 | — | API-01, API-02 | ENT-01, 07, 08, 09, 10, 12, 14, 17 (read) | TS-024 | T-6.3 |
| FR-33 Flow pause and resume | M | E8 | CMP-01, CMP-09 | WF-13 | API-19, API-20 | ENT-17 | TS-013 | T-1.4, T-6.4 |
| FR-34 Salesforce kill switch | M | E7 | CMP-13, CMP-08 | WF-11 | `SB_Integration_Setting__mdt` | ENT-16 | TS-130 | T-2.2, T-5.6 |
| FR-35 Correlation ID and trace | M | E8 | CMP-01, CMP-09, CMP-13 | all | API-33 | ENT-01, 10, 11, 12, 08, 18 (read) | TS-014 | T-1.4, T-6.3 |
| FR-36 Audit trail | M | E8 | CMP-01, CMP-09 | WF-10–13 | API-34 | ENT-18 | TS-015 | T-1.4, T-6.2 |
| FR-37 LWC Sync Monitor | M | E8 | CMP-14 | — | INT-05 → API-01–36 | — | TS-020 | T-6.5 |
| FR-38 Repair actions on blocked items | M | E8 | CMP-09, CMP-03, CMP-02 | WF-02, WF-09 | API-03, API-07, API-09, API-10 | ENT-01, ENT-04, ENT-05 | TS-025 | T-6.4 |
| FR-39 Field policy administration | S | E8 | CMP-09, CMP-03 | WF-10 | API-24, API-25 | ENT-06 | TS-019 | T-6.4 |
| FR-40 Bulk-safe Apex publisher | M-MVP | E2 | CMP-13 | — | MSG-22 | — | TS-021, TS-022 | T-2.2 |
| FR-41 Mock ERP with chaos controls | M-MVP | E4 | CMP-12 | — | ERPAPI-01–14, ERPADM-01–08 | ERP-01–ERP-10 | TS-026, TS-104, TS-133, TS-135 | T-1.8, T-3.4 |
| FR-42 Retention and purge | S | E7 | CMP-08 | WF-17 | — | ENT-01, 04, 08, 11, 12, 13, 14, 15, 16, 20 | TS-132 | T-5.7 |
| FR-43 Record timeline ("Sync Passport") | M | E8 | CMP-09, CMP-11 | WF-01 (duplicates) | API-36 | ENT-05, 01, 20, 10, 11, 12, 08, 14, 07, 16, 18 (read) | TS-027 | T-2.5, T-6.3 |
| FR-44 Dry-run previews | S | E8 | CMP-09 | — | API-07, 09, 10, 13, 14, 17, 18, 23, 30 (`?dryRun=true`) | (read only) | TS-028 | T-6.4 |
| FR-45 Post-repair verification | M | E7 | CMP-08 | WF-11 | API-30 | ENT-16 | TS-029, TS-135 | T-5.6 |

## 3. Non-functional requirements

Verification methods: **T** test, **I** inspection (configuration or code review against a checklist), **A** analysis (a calculation in a document), **D** demonstration (a recorded run).

| NFR | Quality | Design mechanisms | Components | Verification | Alarms / SLOs | Tasks |
|---|---|---|---|---|---|---|
| NFR-01 | Effectively-once effects | Outbox ([ADR-0002](adr/0002-transactional-outbox.md)), two-phase inbox ([ADR-0007](adr/0007-two-phase-inbox.md)), stable `command_id` as Idempotency-Key, business-key uniqueness | CMP-04, 05, 06, 11, 12 | T: TS-101, TS-102, TS-108, TS-129, NT-06 | SLO-06 | T-4.6 |
| NFR-02 | No silent loss | Checkpoint after durable write; quarantine with reason; daily reconciliation | CMP-02, 03, 08 | T: TS-103, TS-111, TS-114 | ALR-04, ALR-05, ALR-12 | T-2.5, T-4.6 |
| NFR-03 | Per-record ordering | FIFO groups by aggregate key ([ADR-0003](adr/0003-sqs-fifo-messaging.md)); head-of-key and head-of-group claims | CMP-03, 05, 06 | T: TS-113, TS-122 (property) | — | T-3.3, T-3.2 |
| NFR-04 | Recoverability (RPO 0, RTO ≤ 5 min) | Durable state only; restart recovery; health probes MGMT-01/02 | all | T: TS-101; D: NT-08 restore drill | ALR-16 | T-4.6, T-7.5 |
| NFR-05 | Replay safety | Listener lag metric; warn 1 h, critical 12 h | CMP-02 | I: ALR-04 thresholds in Terraform; T: TS-024 shows lag | ALR-04, SLO-03 | T-7.1 |
| NFR-06 | Order latency p95 ≤ 30 s | Short saga path; no polling delays | CMP-04, 05, 06 | T: NT-02 | SLO-01 | T-7.3 |
| NFR-07 | Status freshness p95 ≤ 60 s | Writer batching window, LIVE lane priority | CMP-06, 07 | T: NT-03 | SLO-02 | T-7.3 |
| NFR-08 | Throughput at the 10k tier | Org allocations as the ceiling ([15 §1](15-SCALABILITY-AND-RELIABILITY.md)) | all | A: 15 §1; T: NT-01, NT-05 | ALR-20 | T-7.3 |
| NFR-09 | API budget share | Governor ([ADR-0011](adr/0011-api-governor-postgres-token-bucket.md)) | CMP-10 | T: TS-115, NT-05 | ALR-09 | T-4.5 |
| NFR-10 | Availability | Topology A deployed, Topology B documented ([ADR-0013](adr/0013-aws-deployment-topology.md)) | CMP-15 | I: ADR-0013; D: SLO-05 measured on demo days | SLO-05 | T-7.1 |
| NFR-11 | Security | [ADR-0009](adr/0009-salesforce-jwt-bearer-auth.md), [ADR-0010](adr/0010-ops-api-jwt-named-credential.md), [ADR-0017](adr/0017-ssm-parameter-store.md), [14](14-SECURITY-ARCHITECTURE.md) | CMP-09, 10, 13, 15 | T: TS-016, TS-017, log-scan test, NT-07; I: permission-set review | ALR-14, ALR-15 | T-6.2, T-7.4 |
| NFR-12 | Observability | Correlation context (FR-35); metrics and alarms ([16](16-OBSERVABILITY-AND-OPERATIONS.md)) | CMP-01, all | T: TS-014, log-format unit test; I: alarm list vs ALR-01–20 | ALR-01–20 | T-1.4, T-7.1 |
| NFR-13 | Maintainability | ArchUnit ([ADR-0018](adr/0018-module-boundaries-archunit.md)); ADR per decision; docs in the same commit | all | T: architecture tests; I: documentation gate | — | T-1.6 |
| NFR-14 | Testability | Failure catalogue with named tests; local doubles ([ADR-0015](adr/0015-test-infrastructure.md)) | — | I: every FC has a TS ([17 §4](17-TESTING-STRATEGY.md#4-failure-catalogue-and-proving-tests)); T: CI runs without cloud accounts | — | T-1.5, T-2.6 |
| NFR-15 | Cost | Topology A sizing ([ADR-0013](adr/0013-aws-deployment-topology.md)) | CMP-15 | A: ADR-0013 estimate; D: billing evidence after the demo month | ALR-19 | T-7.1 |
| NFR-16 | Extensibility | Transformer registry, field policies, ports ([ADR-0001](adr/0001-modular-hub-monolith.md)) | CMP-03, 06 | A: "add an entity" walkthrough (Product2 path reuses the same mechanisms) | — | T-3.1 |
| NFR-17 | Eventual consistency in 24 h | Reconciliation and repair (WF-11) | CMP-08 | T: TS-012, TS-130 | ALR-12, SLO-04 | T-5.6 |
| NFR-18 | One-command local stack | Docker Compose; Testcontainers | — | D: `docker compose up` from a clean clone; T: CI needs only Docker | — | T-1.5 |
| NFR-19 | Operator reaches a timeline in ≤ 2 interactions | LWC record view and correlation search | CMP-14 | T: TS-020; D: demo step 5 | — | T-6.5 |

## 4. Use cases and business rules

| UC | FRs | Tests |
|---|---|---|
| UC-01 Closed Won → ERP order | FR-16, 17, 20, 21, 25, 40 | TS-001, TS-021 |
| UC-02 Out of stock | FR-18 | TS-119 |
| UC-03 ERP outage during an order | FR-22, FR-19 | TS-106 |
| UC-04 Hub crash mid-saga | FR-17, FR-07 | TS-101, TS-121 |
| UC-05 Fulfilment to Salesforce | FR-15, FR-24 | TS-003 |
| UC-06 Product and price master | FR-14 | TS-004 |
| UC-07 Address Salesforce → ERP | FR-11 | TS-005 |
| UC-08 Address ERP → Salesforce | FR-11, FR-24 | TS-006 |
| UC-09 Concurrent address edits | FR-12, FR-13 | TS-120, TS-131 |
| UC-10 Downtime beyond the replay window | FR-04 | TS-111 |
| UC-11 DLQ inspect and replay | FR-23 | TS-123, TS-129 |
| UC-12 Pause and resume | FR-33 | TS-013 |
| UC-13 Reconciliation | FR-28–30 | TS-012, TS-128 |
| UC-14 API quota pressure | FR-26 | TS-115 |
| UC-15 Trace by correlation ID | FR-35 | TS-014 |
| UC-16 Duplicate and out-of-order ERP events | FR-10, FR-24 | TS-109, TS-110 |

| BR | Enforced by | Tests |
|---|---|---|
| BR-01 one saga per win | FR-16, unique business key | TS-108, TS-021 |
| BR-02 valid lines only | FR-06, FR-08 | TS-002 |
| BR-03 integer minor units | FR-08 | jqwik money properties (T-3.1) |
| BR-04 customer keyed by Account ID | FR-17 (S1) | TS-001 |
| BR-05 stage moved after win | FR-10 | TS-007 |
| BR-06 amendments unsupported | FR-10 | TS-008 |
| BR-07 ERP owns product and price | FR-12, FR-14 | TS-004 |
| BR-08 address LWW 2 s | FR-12 | TS-120, TS-131 |
| BR-09 no delete propagation | FR-09 | TS-009 |
| BR-10 status only moves forward | FR-10, FR-24 | TS-109 |
| BR-11 reservations do not expire | FR-41 ([ASM-17](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md#asm-17)) | TS-026 |
| BR-12 Apex sets PENDING | FR-40 | TS-021 |

## 5. Links marked "—" and why

| Cell | Why it does not apply |
|---|---|
| FR-07, FR-27, FR-29, FR-42 interfaces | Internal behaviour with no external interface; observed through API-01 and metrics |
| FR-08 entities | The canonical model is in memory; it is persisted only inside inbox payloads and outbox messages |
| FR-31, FR-32, FR-37, FR-40, FR-41 workflows | Cross-cutting (security), read-only views, or code outside the hub (Apex, LWC, mock ERP); their behaviour is in [11](11-API-SPECIFICATION.md), [12](12-INTEGRATION-DESIGN.md) and [14](14-SECURITY-ARCHITECTURE.md) rather than in a hub workflow |
| FR-37, FR-40 entities | State lives in Salesforce (metadata, platform event), not in the hub database |
| NFR-14, NFR-18 components | Properties of the build and test set-up, not of a runtime component |
| Alarms / SLOs "—" | The quality is proven by tests or inspection at build time, not watched at runtime |

## 6. Reverse checks

| Check | Result |
|---|---|
| Every component CMP-01–CMP-16 serves at least one requirement | Pass. CMP-15 → NFR-10, NFR-15; CMP-16 → NFR-13 through [ADR-0020](adr/0020-ci-cd-github-oidc.md) and T-1.7, T-7.2 |
| Every entity ENT-01–ENT-20 and ERP-01–ERP-10 is used by a requirement | Pass. ENT-19 `ops_command` → FR-31 (idempotent mutations, TS-018); ENT-20 → FR-43; ENT-03 → FR-07; ENT-17 → FR-33 |
| Every ops-api endpoint names a requirement | Pass ([11 §3](11-API-SPECIFICATION.md#3-api-inventory) inventory column "FR / UC") |
| Every workflow names a requirement | Pass (WF-16 → FR-01, FR-25; WF-17 → FR-42) |
| Every test names a requirement, rule, workflow or invariant | Pass. TS-118 → WF-16 → FR-01/25; TS-125 → RC-11 → NFR-01; TS-018 → FR-31; TS-022 → ADR-0008 → FR-40 |
| Every task names a requirement or a decision | Pass. T-1.2 → ADR-0016; T-1.3 → ENT-03/17/18/19; T-7.6 → all |
| Every FR has at least one test | Pass (45 / 45) after the fixes in §7 |
| Every NFR has a verification | Pass (19 / 19): 16 have at least one test; NFR-10, NFR-15 and NFR-16 rely on inspection, analysis or demonstration with an evidence file |

## 7. Gaps found while building this matrix, and the fixes

| Gap | Fix (same change set) |
|---|---|
| FR-06, FR-32, FR-38 and FR-41 had no named test | Added TS-023 (quarantine), TS-024 (status overview), TS-025 (repair actions), TS-026 (mock ERP contract) to [17 §5](17-TESTING-STRATEGY.md#5-functional-scenario-tests-by-slice); added them to tasks T-3.2, T-6.3, T-6.4, T-3.4 and to milestones M1 and M4 in [20](20-IMPLEMENTATION-ROADMAP.md) |
| TS-127 (echo loop) was in milestone M2 but no task produced it | Added to T-3.2 |
| v0.1.1: the planning reference's \"lost reply\", \"compensation fails\" and \"silent ERP edit\" scenarios had no failure case | FC-33–FC-35 with TS-133–TS-135, in tasks T-4.1, T-4.2, T-5.6 and milestones M2, M3 |
| [17 §10](17-TESTING-STRATEGY.md#10-traceability) required a test for every NFR, which cost and extensibility cannot meet | Rule changed: an NFR may be verified by a named inspection or analysis with an evidence file |
| FR-31's priority text still said "M (read endpoints), M (rest)" after the priority change | Reworded in [05](05-PRODUCT-REQUIREMENTS.md): "M (ships in S6; before then the ops-api is not exposed, T-3.8)" |

## 8. Keeping the matrix true

Any change to a requirement, component, workflow, interface, entity, test or task updates this matrix in the same commit. The quality gate ([`scripts/docs_check.py`](../scripts/docs_check.py)) fails when an FR has no test, an ID in a cell is not defined in its source document, or a defined ID appears nowhere in this matrix.
