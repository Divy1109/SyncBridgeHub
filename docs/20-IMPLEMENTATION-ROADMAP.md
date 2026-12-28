# 20 · Implementation Roadmap

**Status:** v0.1.2 · 17 Dec 2026
**Owner role:** Engineering manager with the staff engineer · **Source of truth for:** slices (S0–S7), milestones (M0–M5), epics (E1–E10), tasks (T-x.y), estimates, critical path and task dependencies
**Related:** [05 requirements](05-PRODUCT-REQUIREMENTS.md) · [17 testing](17-TESTING-STRATEGY.md) · [23 traceability](23-REQUIREMENTS-TRACEABILITY.md) · [21 risks](21-RISK-REGISTER-AND-FUTURE-ROADMAP.md)

After M5, the [console](../console/README.md) was added. [C10](console/C10-CONSOLE-ROADMAP.md) tracks the console tasks and outstanding gates. Fixture delivery leaves CM1 open.

## 1. Planning basis
- **Budget:** the brief (§6.2) estimates SyncBridge at 5–6 weeks to MVP and 8 weeks polished at 12–15 focused hours per week, i.e. **≈ 96–120 hours**. This plan used **120 hours** at v0.1.0; v0.1.1 added the planning reference items ([ASM-29](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md#asm-29): record timeline, dry runs, post-repair verification, extra faults and failure tests) for 6.5 h, so the plan is now **≈ 127 hours**: 118.5 h of slices plus an 8-hour buffer. The planning reference itself estimates a full implementation at 120–170 hours; the cut order in §8 protects the core if hours run short.
- **MVP definition (brief §6.1):** "listener, inbox, outbox, one saga, mock ERP, basic deploy, then deepen". Milestone M1 matches it exactly.
- **Working style:** small steps, one task per commit or a few.
- **Vertical slices:** each slice ends with working, tested behaviour and updated docs; nothing is "done" without its failure tests ([17 §7](17-TESTING-STRATEGY.md)).
- Estimates are planning numbers, not commitments.

## 2. Slices, milestones and budget

| Slice | Name | Objective | Entry criteria | Exit criteria | Est. (h) | Cumulative |
|---|---|---|---|---|---|---|
| S0 | Design baseline | This documentation package reviewed; ADRs accepted or changed; open questions answered | brief | **M0:** ADRs accepted, blocking OQs resolved (OQ-01, domain, licence) | (review ≈ 4, outside the build budget) | 0 |
| S1 | Foundations | Repository, build, platform module, database baseline, test harness, CI | M0 | Empty hub and mock ERP start locally; ArchUnit + Testcontainers + CI green | 12 | 12 |
| S2 | Salesforce ingestion | Org configured; events flow durably into the inbox | S1 | Worked-example Opportunity win produces one inbox row; crash/redelivery tests pass | 16.5 | 28.5 |
| S3 | Order saga MVP | Closed Won → ERP order → Salesforce `SYNCED`, plus a basic AWS deploy | S2 | **M1 MVP:** TS-001, TS-002, TS-021–TS-023 and TS-026 pass locally; TS-001 also once on AWS Topology A (manual) | 26.5 | 55 |
| S4 | Failure hardening | Resilience, DLQ, compensation, timeouts, governor, batching | M1 | **M2:** FC-01–FC-08, FC-12–FC-19, FC-21–FC-27, FC-29, FC-33 and FC-34 green 3 runs in a row | 17 | 72 |
| S5 | Bidirectional data and reconciliation | Address both ways with conflicts, master data, fulfilment, gap/backfill, reconciliation, retention | M2 | **M3:** TS-003–TS-012, TS-029 and FC-09–FC-11, FC-20, FC-28, FC-30–FC-32, FC-35 green | 19 | 91 |
| S6 | Operability and Salesforce UI | ops-api complete with security, audit, masking; LWC Sync Monitor | M3 | **M4:** TS-013–TS-020, TS-024, TS-025, TS-027 and TS-028 green; demo steps 4–5 from the LWC | 17.5 | 108.5 |
| S7 | AWS, CI/CD, load, security, demo | Full Terraform, OIDC deploys, alarms, load and security tests, restore drill, demo | M4 | **M5:** brief demo script run on AWS; evidence files written; README numbers measured | 10 | 118.5 |
| — | Buffer | Unknowns (Boot 4 library gaps, org setup surprises) | — | — | 8 | 126.5 |

## 3. Epics
| Epic | Name | Slices | Components |
|---|---|---|---|
| E1 | Platform foundations | S1 | CMP-01, CMP-16 |
| E2 | Salesforce ingestion | S2, S5 | CMP-02, CMP-10, CMP-13 |
| E3 | Order saga | S3, S4 | CMP-04 |
| E4 | Messaging and ERP | S3, S4 | CMP-05, CMP-06, CMP-11, CMP-12 |
| E5 | Salesforce writes and governor | S3, S4 | CMP-07, CMP-10 |
| E6 | Bidirectional sync and conflicts | S5 | CMP-03 |
| E7 | Reconciliation and recovery | S5 | CMP-08, CMP-02 |
| E8 | Operations | S6 | CMP-09, CMP-14 |
| E9 | Cloud and delivery | S3, S7 | CMP-15, CMP-16 |
| E10 | Quality and evidence | all | — |

## 4. Tasks

Columns: task ID and name with description; prerequisites/dependencies; deliverable and completion criteria; related requirements; components; tests; estimate (h). The slice's objective and entry criteria (§2) apply to every task in it.

### S1 · Foundations (12 h)
| ID | Task | Depends on | Deliverable · done when | Reqs | Comp. | Tests | h |
|---|---|---|---|---|---|---|---|
| T-1.1 | **Repository skeleton:** parent POM, `syncbridge-hub`, `mock-erp`, `contracts/`, `docs/` (this package), `README` | M0 | Builds with `mvnw verify`; docs moved in unchanged | NFR-13 | — | build | 1.5 |
| T-1.2 | **Dependency compatibility spike:** Boot 4.2 with Spring Cloud AWS 4.x, resilience4j-spring-boot4, Flyway, Testcontainers 2.x, grpc/Avro, Micrometer CloudWatch ([09 §10](09-TECHNOLOGY-STACK.md)) | T-1.1 | Versions pinned; pass/fail per library recorded in 09; fallbacks chosen | ADR-0016 | — | spike tests | 2 |
| T-1.3 | **Database baseline:** schemas, roles, grants, control tables (ENT-03, ENT-17, ENT-18, ENT-19) | T-1.2 | Flyway V1–V3 apply from empty in Testcontainers | ENT-03,17,18,19 | CMP-01 | migration test | 1.5 |
| T-1.4 | **Platform module:** typed config, `Clock` port (DB time), correlation context, error catalogue, RFC 9457 handler, leases (WF-15), flow control, audit append, masking policy | T-1.3 | Unit + repository tests green | FR-07, FR-33, FR-35, FR-36 | CMP-01 | TS-121 (partial), unit | 3 |
| T-1.5 | **Test harness:** Testcontainers base classes (PostgreSQL, ElasticMQ, WireMock, Toxiproxy), fixtures (Northwind demo data), Awaitility conventions | T-1.3 | Sample IT runs < 60 s | NFR-14, NFR-18 | — | harness self-test | 1.5 |
| T-1.6 | **ArchUnit rules** (ADR-0018) | T-1.4 | All six rule groups pass and each matches ≥ 1 class | NFR-13 | — | architecture | 1 |
| T-1.7 | **CI `ci.yml`** (build, tests, ArchUnit, Dependency-Check, Trivy placeholder) and Dependabot | T-1.5 | Green run on a PR | ADR-0020 | CMP-16 | CI | 1 |
| T-1.8 | **Mock ERP skeleton:** DB `erp` (ERP-01–10 migrations), API key filter, idempotency filter, admin fault rules | T-1.3 | Mock ERP starts; idempotency test passes | FR-41 | CMP-12 | unit + IT | 0.5 |

### S2 · Salesforce ingestion (16.5 h)
| ID | Task | Depends on | Deliverable · done when | Reqs | Comp. | Tests | h |
|---|---|---|---|---|---|---|---|
| T-2.1 | **Org setup:** custom fields, platform event, CMDT, permission sets, CDC selection, integration user, External Client App + certificate ([12 §2.1](12-INTEGRATION-DESIGN.md)) | M0 (licence, OQs) | Setup checklist completed; JWT login works from a test | FR-01, ADR-0009 | CMP-13 | manual + Apex deploy | 3 |
| T-2.2 | **Apex order publisher:** trigger, handler, publisher, kill switch, tests (bulk 200, rollback) | T-2.1 | Apex tests ≥ 90% coverage; TS-021, TS-022 | FR-40, BR-01, BR-12 | CMP-13 | Apex | 3 |
| T-2.3 | **Salesforce connector:** token provider (WF-16), REST client, `Sforce-Limit-Info` parsing (governor stub) | T-1.4 | Token single-flight; TS-118 | FR-01 | CMP-10 | WireMock IT | 2 |
| T-2.4 | **Pub/Sub client + gRPC fake:** subscribe, flow control, schema cache, keep-alive checkpointing | T-2.3 | Fake replays recorded events; decode tested | FR-01, FR-03 | CMP-10 | component | 3 |
| T-2.5 | **Listener + inbox + checkpoint:** TX-01, multi-record explode, fencing, reconnect back-off, duplicate deliveries recorded (ENT-20) | T-2.4, T-1.4 | TS-103, TS-107, TS-112, TS-121 green | FR-02, FR-03, FR-07 | CMP-02, CMP-11 | component, FC |  4.5 |
| T-2.6 | **Record real events** from the DE org (scrubbed) for tests | T-2.1, T-2.4 | `recorded/` README with origin/date | NFR-14 | — | — | 1 |

### S3 · Order saga MVP (26.5 h) — milestone M1
| ID | Task | Depends on | Deliverable · done when | Reqs | Comp. | Tests | h |
|---|---|---|---|---|---|---|---|
| T-3.1 | **Canonical model and transformers:** `CanonicalOrder` builder (BR-02/03), `TransformerRegistry`, validation chain | T-2.5 | Unit + jqwik money properties | FR-06, FR-08 | CMP-03 | unit, property | 3 |
| T-3.2 | **Inbox processor:** head-of-key claims, echo/stale hooks, outcome statuses, failure recorder (`REQUIRES_NEW`) | T-3.1 | TS-023 (quarantine), TS-125 (lease expiry), TS-127 (echo) and ordering tests | FR-05, FR-06, FR-09, FR-10 | CMP-03, CMP-11 | component | 4 |
| T-3.3 | **Outbox + relay:** appender, head-of-group relay, SQS publisher (ElasticMQ) | T-1.5 | TS-102, TS-122 (property) | FR-20 | CMP-05, CMP-11 | component, property | 3 |
| T-3.4 | **Mock ERP order API:** ERPAPI-01, 04–10; ERP outbox + events publisher; `COMMIT_THEN_DROP` fault; ERPADM-08 silent edit | T-1.8 | TS-026 contract tests pass | FR-41 | CMP-12 | contract |  4.5 |
| T-3.5 | **ERP adapter:** command consumer, ERP client (no resilience yet), `CommandOutcomeListener` | T-3.3, T-3.4 | Commands executed once per command ID | FR-21 | CMP-06 | component | 3 |
| T-3.6 | **Order saga:** orchestrator, steps S1–S5, optimistic versions, business-key uniqueness | T-3.2, T-3.5 | TS-001, TS-002, TS-108 | FR-16, FR-17 | CMP-04 | component | 4 |
| T-3.7 | **Salesforce writer (basic):** write requests, single Composite call per batch, `SfWriteOutcomeListener` | T-2.3 | S5 write succeeds; echo hash stored | FR-25 | CMP-07 | WireMock IT | 2 |
| T-3.8 | **Basic deploy (Topology A minimal):** Terraform network + EC2 + RDS + SQS + SSM; Compose with Caddy; manual deploy | T-3.6, T-3.7 | Worked example runs on AWS once with the DE org; the ops-api is **not** exposed until S6 (Caddy serves health only) | NFR-10 | CMP-15 | manual E2E (evidence) | 3 |

### S4 · Failure hardening (17 h) — milestone M2
| ID | Task | Depends on | Deliverable · done when | Reqs | Comp. | Tests | h |
|---|---|---|---|---|---|---|---|
| T-4.1 | **Resilience stack** around the ERP (§3.3 of 12); stop polling when OPEN; circuit audit events | M1 | TS-104, TS-105, TS-106, TS-133 | FR-22 | CMP-06 | FC |  3.5 |
| T-4.2 | **Compensation** (C3, C2, C0), pivot rule, validation failure path | M1 | TS-119, TS-134; INV-04 test | FR-18 | CMP-04 | FC |  2.5 |
| T-4.3 | **Saga sweeper and operator hooks** (retry/force application services) | T-4.2 | TS-126 | FR-19 | CMP-04 | component | 1.5 |
| T-4.4 | **DLQ path:** fast dead-lettering of permanent errors, `DlqIngestor`, `DlqReplayService` | T-4.1 | TS-123, TS-124, TS-129 | FR-23 | CMP-11 | FC | 3 |
| T-4.5 | **Governor:** lanes, floors, adaptive refill, limit pause; writer batching up to 200 and coalescing | M1 | TS-010, TS-011, TS-115, TS-116, TS-117; jqwik governor properties | FR-25, FR-26, FR-27 | CMP-07, CMP-10 | property, FC | 4 |
| T-4.6 | **Crash suite:** kill at each step, SQS and DB outages | T-4.1–T-4.5 | TS-101, TS-113, TS-114 green 3 runs | NFR-01, NFR-04 | all | FC | 2.5 |

### S5 · Bidirectional data and reconciliation (19 h) — milestone M3
| ID | Task | Depends on | Deliverable · done when | Reqs | Comp. | Tests | h |
|---|---|---|---|---|---|---|---|
| T-5.1 | **Field policies and conflict resolver** (three-way, field groups, cases) | M2 | jqwik resolver properties; TS-131 (TS-120 with T-5.2) | FR-11, FR-12, FR-13 | CMP-03 | property, FC | 4 |
| T-5.2 | **Address sync both ways** (MSG-07 with If-Match; ERP events MSG-11) | T-5.1 | TS-005, TS-006, TS-120; manual resolution (API-23 service) | FR-11 | CMP-03, CMP-06 | component | 2 |
| T-5.3 | **ERP event intake + master data + fulfilment** (MSG-10, 12, 13; Product2/PricebookEntry upserts; status rank) | M2 | TS-003, TS-004, TS-109, TS-110 | FR-14, FR-15, FR-24 | CMP-06, CMP-07 | component, FC | 3 |
| T-5.4 | **Order-state rules** (BR-05, BR-06, BR-09) | T-5.1 | TS-007, TS-008, TS-009 | FR-10 | CMP-03 | component | 1.5 |
| T-5.5 | **Gap detection and backfill** (REST + Bulk 2.0) | M2 | TS-111 | FR-04 | CMP-02, CMP-10 | FC | 3 |
| T-5.6 | **Reconciliation and repair** (incremental + weekly full, in-flight exclusion, auto-repair rules, missing saga, post-repair verification) | T-5.3 | TS-012, TS-029, TS-128, TS-130, TS-135 | FR-28, FR-29, FR-30, FR-34, FR-45 | CMP-08 | component, FC |  4.5 |
| T-5.7 | **Retention purge** | T-5.6 | TS-132 | FR-42 | CMP-08 | IT | 1 |

### S6 · Operability and Salesforce UI (17.5 h) — milestone M4
| ID | Task | Depends on | Deliverable · done when | Reqs | Comp. | Tests | h |
|---|---|---|---|---|---|---|---|
| T-6.1 | **Verify External Credential JWT protocol in the org** (claims, principals, sequence) and record the result; choose fallback if needed | M3 | Decision recorded (ADR-0010 updated) | FR-31, ADR-0010 | CMP-14 | manual | 1 |
| T-6.2 | **ops-api security:** resource server, certificate rotation support, roles, rate limits, idempotency (`ops_command`), audit | T-6.1 | JWT negative tests; TS-016, TS-018 | FR-31, FR-36 | CMP-09 | API, security | 3 |
| T-6.3 | **ops-api read endpoints** (API-01, 02, 04–06, 08, 11, 12, 15, 16, 19, 21, 22, 24, 27–29, 32–34, 36) with masking, record timeline (\"Sync Passport\") | T-6.2 | TS-014, TS-017, TS-024, TS-027 | FR-32, FR-35, FR-43 | CMP-09 | API |  5 |
| T-6.4 | **ops-api mutations** (API-03, 07, 09, 10, 13, 14, 17, 18, 20, 23, 25, 26, 30, 31, 35) with dry-run previews | T-6.2 | TS-013, TS-015, TS-019, TS-025, TS-028 | FR-33, FR-38, FR-39, FR-44 | CMP-09 | API |  4.5 |
| T-6.5 | **LWC Sync Monitor + `syncRecordStatus` + Apex controller + Named Credential** | T-6.3, T-6.4 | Jest tests; TS-020; demo steps 4–5 from the LWC | FR-37 | CMP-14 | Jest, Apex, manual | 4 |

### S7 · AWS, CI/CD, load, security, demo (10 h) — milestone M5
| ID | Task | Depends on | Deliverable · done when | Reqs | Comp. | Tests | h |
|---|---|---|---|---|---|---|---|
| T-7.1 | **Full Terraform:** alarms ALR-xx, dashboard, budget, ECR lifecycle, IAM hardening; Topology B module documented | M4 | `apply`/`destroy` clean; only the bootstrap stack (state bucket, OIDC provider, deploy role) left | NFR-15 | CMP-15 | Terraform checks | 2.5 |
| T-7.2 | **Deploy workflows with OIDC** (`deploy.yml`, `destroy.yml`, `salesforce.yml`) | T-7.1 | Approved deploy from GitHub | ADR-0020 | CMP-16 | CI | 1.5 |
| T-7.3 | **Load tests** NT-01–NT-05 | T-7.2 | `docs/evidence/load-<date>.md` with measured numbers | NFR-06, 07, 08 | all | load | 2 |
| T-7.4 | **Security tests** NT-07 + permission-set review | T-7.2 | Evidence files; no HIGH open | NFR-11 | all | security | 1.5 |
| T-7.5 | **Restore drill** RB-12 | T-7.1 | Evidence with RTO | NFR-04 | — | DR | 1 |
| T-7.6 | **Demo and polish:** brief demo script on AWS, README with measured numbers, final docs pass (25 §8 gate) | T-7.3–T-7.5 | `docs/evidence/demo-<date>.md`; README updated | all | all | manual E2E | 1.5 |

## 5. Critical path

**T-1.1 → T-1.2 → T-1.3 → T-1.4 → T-2.3 → T-2.4 → T-2.5 → T-3.1 → T-3.2 → T-3.6 → T-3.8 (M1) → T-4.1 → T-4.6 (M2) → T-5.1 → T-5.3 → T-5.6 (M3) → T-6.1 → T-6.2 → T-6.4 → T-6.5 (M4) → T-7.1 → T-7.2 → T-7.3 → T-7.6 (M5)**

Parallel work off the critical path: T-1.8/T-3.4 (mock ERP), T-2.1/T-2.2 (Salesforce org and Apex, needs only M0), T-3.3 (relay), T-3.7 (writer), T-4.5 (governor), T-5.5 (backfill), T-5.7 (retention).

Highest schedule risks on the path: T-1.2 (library compatibility with Boot 4.2), T-2.4 (Pub/Sub client without an official Java SDK), T-6.1 (External Credential JWT behaviour), T-3.8 (domain and TLS for the first AWS deploy).

## 6. Dependency graph

```mermaid
flowchart LR
    M0((M0 design accepted)) --> T11[T-1.1 skeleton] --> T12[T-1.2 compat spike] --> T13[T-1.3 DB baseline] --> T14[T-1.4 platform]
    T13 --> T15[T-1.5 test harness] --> T17[T-1.7 CI]
    T14 --> T16[T-1.6 ArchUnit]
    T13 --> T18[T-1.8 mock ERP skeleton]
    M0 --> T21[T-2.1 org setup] --> T22[T-2.2 Apex publisher]
    T14 --> T23[T-2.3 SF connector] --> T24[T-2.4 Pub/Sub + fake] --> T25[T-2.5 listener + inbox]
    T21 --> T26[T-2.6 recordings]
    T25 --> T31[T-3.1 canonical] --> T32[T-3.2 processor] --> T36[T-3.6 saga]
    T15 --> T33[T-3.3 outbox relay] --> T35[T-3.5 ERP adapter]
    T18 --> T34[T-3.4 mock ERP API] --> T35 --> T36
    T23 --> T37[T-3.7 writer basic] --> T38[T-3.8 basic deploy]
    T36 --> T38 --> M1((M1 MVP))
    M1 --> T41[T-4.1 resilience] --> T44[T-4.4 DLQ]
    M1 --> T42[T-4.2 compensation] --> T43[T-4.3 sweeper]
    M1 --> T45[T-4.5 governor + batching]
    T41 & T43 & T44 & T45 --> T46[T-4.6 crash suite] --> M2((M2))
    M2 --> T51[T-5.1 conflicts] --> T52[T-5.2 address] & T54[T-5.4 order rules]
    M2 --> T53[T-5.3 ERP events + master data] --> T56[T-5.6 reconciliation] --> T57[T-5.7 retention]
    M2 --> T55[T-5.5 backfill]
    T52 & T54 & T55 & T57 --> M3((M3))
    M3 --> T61[T-6.1 verify JWT protocol] --> T62[T-6.2 ops security] --> T63[T-6.3 reads] & T64[T-6.4 mutations] --> T65[T-6.5 LWC] --> M4((M4))
    M4 --> T71[T-7.1 Terraform] --> T72[T-7.2 OIDC deploys] --> T73[T-7.3 load] & T74[T-7.4 security] --> T76[T-7.6 demo]
    T71 --> T75[T-7.5 restore drill] --> T76 --> M5((M5 demo-ready))
```

## 7. Definition of done (every task)
1. Behaviour implemented within module boundaries; ArchUnit green.
2. Tests named for the failure they prove; listed TS/FC green locally and in CI.
3. Docs updated in the same commit.
4. Hours spent recorded against the estimate.

## 8. Scope cut order

If cumulative hours run more than 20% over plan (RSK-09's trigger), cut in this order. The order follows the planning reference's priority ([ASM-29](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md#asm-29)): backend reliability first; Salesforce UI second.

| # | Cut | Saves (≈ h) | What still demonstrates it |
|---|---|---|---|
| 1 | LWC trimmed to two tabs, Overview and Record (with the timeline); Sagas, DLQ, Conflicts and Reconciliation tabs deferred | 2 | The same data through the ops-api in the demo (curl or a saved request collection) |
| 2 | FR-44 dry-run previews (priority S) | 1.5 | The recovery actions themselves and their idempotency tests |
| 3 | FR-39 field-policy administration (priority S): policies changed by migration only | 1 | Seeded policies; TS-120 |
| 4 | RSK-09 contingency: S5 cut to the address and order status; reconciliation compares orders only | 4 | FC-28, FC-35 on orders |
| 5 | Load tests reduced to NT-01 and NT-04 | 1 | Evidence file with the measured subset |

Never cut: the inbox, outbox and saga with their M1 and M2 failure tests, the mock ERP faults, the record timeline (FR-43), and the rule that only measured numbers are published.
