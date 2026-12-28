# ADR-0001 · Modular hub monolith with role profiles

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | NFR-10, NFR-13, NFR-16 · [07 §2, §4, §6](../07-SYSTEM-ARCHITECTURE.md) · [ADR-0018](0018-module-boundaries-archunit.md) |

## Context
The brief (§2.4) asks for "one hub Spring Boot app whose roles (listener, relay, consumer, writer, reconciler, ops-api) are toggled by Spring profiles, plus a separate mock-erp service", reasoning "one developer, one release unit, yet each role can be scaled out separately later". The hub has eight responsibilities with very different load and failure profiles: a long-lived gRPC stream, queue consumers, a polling relay, a rate-limited Salesforce writer, a nightly reconciler and an HTTP API. LedgerCore is also a modular monolith.

## Problem
How do we package eight responsibilities so one person can build and release them within ~110 hours, run them cheaply on one small host, and still scale or isolate a role later without rewriting code?

## Decision
1. One deployable `syncbridge-hub` (one Maven module, one image). Internal modules are Java packages `dev.syncbridge.<module>` (platform, ingest, sync, saga, messaging, erp, sfwriter, salesforce, recon, ops) with dependency rules enforced by ArchUnit (ADR-0018).
2. Runtime roles are Spring profiles: `listener`, `consumer`, `relay`, `writer`, `reconciler`, `ops-api`; profile `all` enables every role (local and Topology A demo).
3. **Roles never call each other in memory.** They hand work over only through PostgreSQL tables (inbox, outbox, `sf_write_request`, `ops_command`) or SQS. Splitting roles into separate tasks therefore changes configuration, not code.
4. Every scheduled loop or listener bean is conditional on its role; health groups report only the enabled roles.
5. `mock-erp` is a separate deployable with its own database `erp`, because it stands for an external system and must fail independently (chaos rules, FR-41).

## Alternatives considered
| Option | Why not chosen |
|---|---|
| One microservice per component (8 services) | Eight pipelines, images and configs for one developer; the sync→saga→outbox path would need distributed calls where one local transaction is correct today; higher AWS cost |
| One unstructured Spring Boot app | No enforceable boundaries; any role's bug can reach any table; cannot run roles separately |
| Serverless (Lambda per role) | Excluded by the brief; the Pub/Sub API stream is long-lived and conflicts with Lambda's 15-minute limit; cold starts on the saga path |
| Two services (ingest, everything else) | Splits before there is evidence of need; still pays the multi-service cost |

## Advantages
- One build, one image, one release and one version number; local start with one command (NFR-18).
- Local ACID transactions across modules where the design needs them (inbox status + saga + outbox in one commit).
- Roles can be scaled separately in Topology B (ECS services per role group) with no code change.

## Disadvantages
- A dependency upgrade or crash bug in one module affects every role in the same process.
- The image carries code for all roles even when only one runs (larger image, ~10–15 s longer start, to be measured).
- Boundaries depend on ArchUnit rules and discipline rather than network separation.

## Consequences
- Connection pools, thread pools and SQS listener concurrency are configured per role.
- Leader election (FR-07, `platform.leader_lease`) is required because two processes may both enable `listener`.
- Topology B groups roles as: `listener` (exactly 1 active), `consumer+relay+writer` (1..n), `reconciler` (1), `ops-api` (1..n) — see [19](../19-INFRASTRUCTURE-AND-DEPLOYMENT.md).

## Risks
| Risk | Mitigation |
|---|---|
| Cross-module shortcuts creep in (calling another module's repository) | ArchUnit test fails the build (ADR-0018) |
| Misconfigured profiles start two listeners | Leader lease; second listener stays standby and reports `STANDBY` in health |
| A future split needs an in-memory call that already exists | Rule 3 forbids such calls from day one; ArchUnit checks that role entry points only depend on application services and ports |

## Technical justification
The brief's own reasoning holds: the throughput ceiling is the Salesforce org's allocations (brief §2.9), not JVM capacity, so independent scaling is a later option, not a day-one need. Handing work over through durable tables is already required for correctness (outbox, inbox), so it doubles as the seam for a later split at no extra cost.
