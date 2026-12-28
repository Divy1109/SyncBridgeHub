# 21 · Risk Register and Future Roadmap

**Status:** v0.1.1 · 14 Dec 2026
**Owner role:** Engineering manager with the principal architect · **Source of truth for:** project and technical risks (RSK-xx), known limitations (LIM-xx), deliberate trade-offs (TO-xx), future evolution
**Related:** [22 assumptions and open questions](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md) · [14 §11 threats](14-SECURITY-ARCHITECTURE.md) · [15 failure modes](15-SCALABILITY-AND-RELIABILITY.md) · [20 roadmap](20-IMPLEMENTATION-ROADMAP.md)

## 1. Scoring
Probability (P) and impact (I): 1 low, 2 medium, 3 high. Score = P × I: **6–9 High**, 3–4 Medium, 1–2 Low. Security threats are scored separately in [14 §11](14-SECURITY-ARCHITECTURE.md); operational failure modes in [15 §6](15-SCALABILITY-AND-RELIABILITY.md).

## 2. Risk register

| ID | Risk | Category | P | I | Score | Mitigation | Contingency | Trigger / signal | Owner |
|---|---|---|:-:|:-:|:-:|---|---|---|---|
| RSK-01 | A key library (Spring Cloud AWS, Resilience4j Boot 4 starter, Testcontainers 2) is not compatible with Spring Boot 4.2 | Technical | 2 | 2 | 4 M | Spike T-1.2 first; versions pinned in [09](09-TECHNOLOGY-STACK.md) | Use the plain AWS SDK v2 / core Resilience4j without starters | Spike failure | Owner |
| RSK-02 | Building the Pub/Sub API client in Java takes longer than planned (no official Java SDK) | Delivery | 2 | 3 | 6 H | Generate stubs from the pinned proto; follow Salesforce's published examples; gRPC fake early (T-2.4) | Use buffer hours; narrow to one channel first | T-2.4 > 5 h | Owner |
| RSK-03 | Developer Edition allocations differ from the assumed values (deliveries, API calls, CDC entities) | Platform | 2 | 2 | 4 M | Read `/limits` at startup; governor never hard-codes the max | Reduce demo volume; document measured limits | `/limits` values | Owner |
| RSK-04 | External Credential JWT protocol does not support the planned principals/claims | Platform | 2 | 2 | 4 M | Verify in T-6.1 before building the LWC | Occurred 17 Dec 2026: no per-principal `sub`; `sub` is a formula over the custom permissions (ADR-0010 amendment); next fallback: one External Credential per role | T-6.1 result | Owner |
| RSK-05 | No API-only integration licence in the DE org | Platform | 2 | 1 | 2 L | Check in T-2.1 | Standard user with the same permission set and login IP restriction | T-2.1 | Owner |
| RSK-06 | External Client App setup differs from Connected App guidance found online | Platform | 1 | 2 | 2 L | Use current Salesforce docs; record steps | Ask Salesforce support to enable Connected App creation (possible per org) | JWT login fails | Owner |
| RSK-07 | No domain name ready when the first AWS deploy needs HTTPS for the Named Credential | Delivery | 3 | 2 | 6 H | Decide the domain at M0 ([OQ list](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md)) | Deploy without the LWC path first (M1 does not need it) | M0 checklist | Owner |
| RSK-08 | AWS spend exceeds the target | Cost | 2 | 1 | 2 L | Topology A, destroy between demos, budgets at US$20/US$30 | Stop the instance; snapshot and delete RDS | ALR-19 | Owner |
| RSK-09 | Scope grows beyond the ≈ 127-hour plan | Delivery | 3 | 2 | 6 H | MVP first (brief), slices with exit criteria, deferred list (§5) | Apply the cut order in [20 §8](20-IMPLEMENTATION-ROADMAP.md#8-scope-cut-order) (LWC first, then S priorities, then S5 scope) | Cumulative hours > plan by 20% | Owner |
| RSK-10 | Echo deliveries consume most of the event allocation | Platform | 2 | 2 | 4 M | Measure in S7; batching keeps writes few | Evaluate CDC filters or field placement (T2 tier) | ALR-20 | Owner |
| RSK-11 | FIFO head-of-line blocking delays one order for hours | Technical | 2 | 1 | 2 L | Fast dead-lettering for permanent errors; alarms on age | Operator replay/discard | ALR-03 | Owner |
| RSK-12 | Clock skew between ERP and Salesforce misorders last-writer-wins | Technical | 1 | 2 | 2 L | 2 s tolerance → manual review; skew metric | Switch the group to `MANUAL_REVIEW` | Skew > 1 s | Owner |
| RSK-13 | Test doubles (ElasticMQ, gRPC fake, WireMock) hide behaviour of the real services | Quality | 2 | 2 | 4 M | LocalStack parity job; manual runs against the DE org per slice; recorded payloads | Fix and add a regression test | Demo failures | Owner |
| RSK-14 | Virtual-thread pinning on Java 21 reduces throughput | Technical | 1 | 2 | 2 L | JFR check in load tests | Move to Java 25 | Pinning events in JFR | Owner |
| RSK-15 | Single-instance outage during a live demo | Demo | 1 | 3 | 3 M | Rehearse; health checks; RB-05 restart | Recorded demo video as backup | — | Owner |
| RSK-16 | Salesforce release changes (API version behaviour, Pub/Sub, ECA policies) during the build | Platform | 1 | 2 | 2 L | Pin API version; read release notes per release | Adjust connector | Release notes | Owner |
| RSK-17 | A secret or personal data leaks through a public repository or screenshot | Security | 1 | 3 | 3 M | Private repo until reviewed; push protection; `.gitignore`; synthetic data; screenshot review | Rotate secrets (RB-09–11); rewrite history only on this repository with care | Secret scanning alert | Owner |
| RSK-18 | Reviewers see the JdbcClient deviation as not following the brief | Perception | 2 | 1 | 2 L | ADR-0006 and OQ-01 | Hybrid JPA for CRUD aggregates | the owner's decision | Owner |
| RSK-19 | Real or proprietary data is used by accident | Compliance | 1 | 3 | 3 M | Review checklist; synthetic data only | Remove and rewrite | Review | Owner |
| RSK-20 | The code drifts from the design (shortcuts across modules, skipped docs) | Quality | 2 | 2 | 4 M | ArchUnit, documentation gate, review of each commit | Revert; add a rule or test | Gate failures | Owner |
| RSK-21 | LocalStack terms or auth changes further | Tooling | 1 | 1 | 1 L | ElasticMQ default | Drop the parity job | — | Owner |
| RSK-22 | Let's Encrypt rate limits during repeated rebuilds | Tooling | 1 | 1 | 1 L | Persist Caddy data volume; staging CA for tests | Wait for the window | ACME errors | Owner |
| RSK-23 | Developer Edition data storage (5 MB; most records count as about 2 KB, so roughly 2,500 records) fills up with demo Opportunities, line items and products | Platform | 2 | 2 | 4 M | Small synthetic seed ([ASM-12](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md#asm-12)); the 10,000-record tier is tested against the gRPC fake and WireMock, not the org | Delete old demo Opportunities; use a scratch org for volume demos | Setup → Storage Usage above 70% | Owner |

**High risks to manage first:** RSK-02 (Pub/Sub client), RSK-07 (domain), RSK-09 (scope).

## 3. Risk map
| Impact ↓ / Probability → | Low (1) | Medium (2) | High (3) |
|---|---|---|---|
| High (3) | RSK-15, RSK-17, RSK-19 | RSK-02 | — |
| Medium (2) | RSK-06, 12, 14, 16 | RSK-01, 03, 04, 10, 13, 20, 23 | RSK-07, RSK-09 |
| Low (1) | RSK-21, 22 | RSK-05, 08, 11, 18 | — |

## 4. Known limitations and deliberate trade-offs

### 4.1 Known limitations of v1
| ID | Limitation | Why | Effect | Possible future work |
|---|---|---|---|---|
| LIM-01 | No order amendment or cancellation from Salesforce after Closed Won | Keeps the saga to one direction (BR-05, BR-06) | Changes open visible cases instead | Amendment/cancel saga (§5) |
| LIM-02 | Mock ERP reservations never expire | Simplicity ([ASM-17](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md#asm-17)) | Reconciliation finds orphans | Expiry + renewal |
| LIM-03 | One currency per order; Opportunity amount must equal the sum of lines (no discounts) | Integer maths and simple validation | Discounted orders fail validation with a clear message | Discount lines |
| LIM-04 | One Salesforce org, one ERP, one tenant | Scope | — | Per-tenant queues and schemas (T3 tier) |
| LIM-05 | Deletes are not propagated | Safety (BR-09) | Deleted Accounts flagged, not removed | Soft-delete sync on request |
| LIM-06 | Opportunity, not the Salesforce Order object, drives orders | brief scenario; fewer objects in DE | — | Order object support |
| LIM-07 | Plain HTTP between hub and mock ERP inside the host/VPC | Simulator | Accepted risk SEC-A3 | TLS/mTLS to a real ERP |
| LIM-08 | No high availability in the demo | Cost (NFR-10) | Instance or AZ loss stops the demo | Topology B |
| LIM-09 | Operator identity asserted by Apex, not signed | Named principals | Accepted risk SEC-A2 | Per-user principals if verified |
| LIM-10 | Throughput bounded by Developer Edition allocations (≈ 1,400 orders/day theoretical) | Platform limits | — | Production org |
| LIM-11 | ops-api rate limits are per process | No shared limiter | Limits multiply with instances | Database or Redis limiter |
| LIM-12 | No distributed trace backend | Cost | Timeline from DB instead | X-Ray via ADOT |
| LIM-13 | Secret rotation is manual | SSM standard tier | Runbooks | Secrets Manager rotation |
| LIM-14 | No personal-data erasure workflow | Synthetic data only | — | Erasure job across tables |
| LIM-15 | Reconciliation is daily | API budget | Missed events can take up to 24 h to repair | More frequent incremental runs |
| LIM-16 | Very large orders (beyond the platform event field size) are rejected | Snapshot in one event | Clear validation error | Chunked snapshots or query-back |
| LIM-17 | ERP semantics are simplified (no partial shipments, back-orders, credit holds) | Mock ERP | — | Richer ERP model |

### 4.2 Deliberate trade-offs
| ID | We chose | Over | Because | We give up |
|---|---|---|---|---|
| TO-01 | Modular monolith with role profiles (ADR-0001) | Microservices | One developer, one release, local transactions | Process isolation between roles |
| TO-02 | JdbcClient with explicit SQL (ADR-0006) | Spring Data JPA | Queue-like SQL must be visible | "JPA" keyword, some boilerplate |
| TO-03 | PostgreSQL token bucket (ADR-0011) | Redis | No second datastore | ~1 ms per acquisition |
| TO-04 | ElasticMQ default (ADR-0015) | LocalStack only | No account/token for tests | Some AWS fidelity |
| TO-05 | EC2 + Compose (ADR-0013) | ECS Fargate | Cost | High availability, autoscaling |
| TO-06 | Named principals per role (ADR-0010) | Per-user principals | Verified platform feature, roles from permission sets | Signed actor identity |
| TO-07 | Platform-event order intake (ADR-0008) | CDC + queries | Consistent snapshot, no API calls | Some logic in Apex |
| TO-08 | Database-built timeline (ADR-0014) | Trace backend | Cost; operators need record history | Span visualisation |
| TO-09 | At-least-once transport + idempotent consumers | "Exactly-once" infrastructure | Exactly-once delivery is not available end to end across Salesforce, SQS and an HTTP ERP | Simplicity of reasoning about duplicates (handled by design) |
| TO-10 | Field groups with three-way comparison (ADR-0012) | Per-field two-way rules | No mixed addresses, true conflict detection | Extra state in `sync_record` |

## 5. Future roadmap (after v1)

| Horizon | Item | Value | Depends on |
|---|---|---|---|
| v1.1 | Echo reduction (CDC filters or field placement) | More orders per allocation | Measurements from S7 |
| v1.1 | Bulk conflict resolution by policy | Faster recovery after outages | — |
| v1.1 | Per-user External Credential principals | Signed actor identity | T-6.1 findings |
| v1.1 | Credit limit as a second customer field group (ERP source of truth), so concurrent edits to *different* fields are both kept (planning reference scenario 36) | Shows field-level policies beyond the address | Salesforce custom field, ERP column |
| v1.2 | Order amendment and cancellation saga from Salesforce | Removes LIM-01 | Business rules |
| v1.2 | Reservation expiry and renewal in the mock ERP | Removes LIM-02 | — |
| v1.2 | Personal-data erasure workflow | Privacy readiness | — |
| v2 | Topology B on ECS with autoscaling, Multi-AZ RDS, WAF, X-Ray | Production shape | Budget |
| v2 | Inbox monthly partitioning and S3 archive | Scale tier T2 | > 5M rows |
| v2 | Redis-backed governor and rate limits | Many hub processes | Lock-wait trigger |
| v2 | Adapter for a real ERP API (contract-tested against the same ports) | Real-world integration | ERP choice |
| v3 | Multi-tenant (per-tenant queues, schemas) | Scale tier T3 | Product decision |

## 6. Review cadence
Risks and limitations are reviewed at every milestone (M0–M5): scores updated, closed risks marked `Closed · <date>` (rows are never deleted), new risks added with the next free ID.
