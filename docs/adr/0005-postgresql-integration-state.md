# ADR-0005 · PostgreSQL as the single integration state store

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | ENT-01–ENT-20 · NFR-01, NFR-04, NFR-15 · [10](../10-DATABASE-DESIGN.md) · ADR-0011 |

## Context
The brief lists "PostgreSQL (RDS) … Inbox, outbox, saga state, sync map" as essential and "Redis … Optional (start with Postgres)" for distributed rate-limit tokens.

## Problem
Where does the hub keep its durable state (inbox, outbox, sagas, sync map, conflicts, governor tokens, leases, audit) so that every state change and its follow-up work commit atomically, at demo cost?

## Decision
1. One PostgreSQL 17 database `syncbridge`, one schema per owning module (`ingest`, `sync`, `saga`, `messaging`, `sfwriter`, `salesforce`, `recon`, `platform`). A module reads and writes only its own schema; cross-module data goes through application services (ADR-0018).
2. Governor tokens (`salesforce.api_budget`) and leader leases (`platform.leader_lease`) also live in PostgreSQL; Redis is deferred until measured contention says otherwise (ADR-0011).
3. Demo hosting: Amazon RDS for PostgreSQL `db.t4g.micro`, single-AZ, 20 GB gp3, automated backups 7 days (*amended 16 Dec 2026:* 1 day while the AWS account is on the free plan, which refuses more; RB-12 restores within that day). The mock ERP uses a **separate database** `erp` on the same instance with its own login (cost); there are no cross-database queries.
4. Database roles: `syncbridge_migrator` (owns objects, Flyway only), `syncbridge_app` (runtime DML on listed tables), `syncbridge_retention` (DELETE on purgeable tables), `syncbridge_readonly` (reconciler replica and reporting, later).
5. Database time (`now()`) is the clock for leases, deadlines and ordering decisions.

## Alternatives considered
| Option | Why not chosen |
|---|---|
| DynamoDB | No `SKIP LOCKED`, no multi-table ad-hoc queries for reconciliation and traces, conditional writes only per item |
| Redis for queues and tokens | Durability depends on persistence settings; second datastore to secure and pay for |
| Separate RDS instance for the mock ERP | Roughly doubles database cost for a simulator |
| Aurora Serverless v2 | Minimum capacity cost is higher than a micro instance at idle |
| Schema per table group but shared by all modules | Loses ownership boundaries and least-privilege grants |

## Advantages
- Atomic commits across inbox status, saga state, outbox rows and write requests.
- `FOR UPDATE SKIP LOCKED`, `DISTINCT ON`, `ON CONFLICT`, partial indexes and `jsonb` cover every queue-like access pattern.
- One backup and restore story; point-in-time recovery from RDS.

## Disadvantages
- The database is a single point of failure in the demo topology (single-AZ).
- Queue tables cause write churn and need vacuum tuning and retention.
- Sharing one instance with the mock ERP couples their resource use.

## Consequences
- Every table carries `created_at`/`updated_at` from database time; enums are text with `CHECK` constraints.
- Retention jobs (FR-42) are part of the design, not an afterthought.
- Multi-AZ and a read replica for the reconciler are described in [15](../15-SCALABILITY-AND-RELIABILITY.md) and [19](../19-INFRASTRUCTURE-AND-DEPLOYMENT.md), not deployed.

## Risks
| Risk | Mitigation |
|---|---|
| `db.t4g.micro` CPU credits exhausted during backfill | Backfill lane throttled by the governor; CloudWatch `CPUCreditBalance` alarm |
| Connection exhaustion with several roles | Hikari pool per role (sum ≤ 40 against `max_connections` ≈ 80 on micro, to verify) |
| Outbox/inbox bloat | Partial indexes, purge jobs, autovacuum thresholds per table ([10 §8](../10-DATABASE-DESIGN.md#8-data-retention-strategy)) |

## Technical justification
The correctness of the outbox, the inbox and the saga all depend on one local transaction spanning them; only a relational store with row locks gives that at this cost and complexity.
