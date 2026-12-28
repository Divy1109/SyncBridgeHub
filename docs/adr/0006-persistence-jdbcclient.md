# ADR-0006 · Persistence with Spring JdbcClient and explicit SQL (deviation from the brief)

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | FR-02, FR-16, FR-20 · ENT-01, ENT-10, ENT-12 · [10](../10-DATABASE-DESIGN.md) · [09](../09-TECHNOLOGY-STACK.md) |

## Context
The brief lists "PostgreSQL (RDS) + Spring Data JPA + Flyway" and "`@Version` optimistic locking on saga rows". The hub's hottest data access is queue-like: `FOR UPDATE SKIP LOCKED`, `DISTINCT ON`, `INSERT … ON CONFLICT DO NOTHING RETURNING`, conditional `UPDATE … WHERE status = ? AND version = ?`, lease renewals and partial indexes.

## Problem
Which persistence approach makes these statements explicit, keeps transaction boundaries predictable, and is still recognisable to reviewers who expect JPA from the brief?

## Decision
1. Use Spring `JdbcClient` with explicit SQL in adapter-layer repositories (`<module>.adapter.persistence`). Row mappers are records; no lazy loading, no persistence context.
2. Implement the brief's `@Version` intent explicitly: `UPDATE saga.saga_instance SET …, version = version + 1 WHERE id = :id AND version = :version`; zero affected rows raises `OptimisticConflictException`, handled by retry (≤ 3) in the orchestrator.
3. Flyway owns the schema (`db/migration/V<n>__<description>.sql`), run by `syncbridge_migrator` before the app starts.
4. **Fallback offered to the owner:** if JPA must appear (résumé keyword), use Spring Data JPA only for simple CRUD aggregates (`field_policy`, `conflict_case`, `reconciliation_run`) and keep `JdbcClient` for the queue tables. This hybrid is documented but not the default.

## Alternatives considered
| Option | Why not chosen |
|---|---|
| Spring Data JPA everywhere (brief) | Queue statements need native queries anyway; flush ordering and dirty checking add hidden writes inside the transactions whose exact content matters most |
| Spring Data JDBC | Aggregate model fits CRUD, still needs `@Query` for every queue statement |
| jOOQ | Type-safe SQL but adds code generation to the build and a learning curve; benefit small for ~60 statements |
| MyBatis | XML or annotation mappers; no advantage over `JdbcClient` here |

## Advantages
- Every SQL statement that guarantees correctness is visible in code review and testable against real PostgreSQL.
- No N+1 or lazy-loading surprises; transaction content is exactly what the code says.

## Disadvantages
- More boilerplate (mappers, parameter binding).
- No derived query methods.
- "JPA" disappears from the stack unless the hybrid is chosen.

## Consequences
- Repository integration tests run against Testcontainers PostgreSQL 17 (ADR-0015), never H2.
- A `SqlStatements` review checklist item: every multi-row claim uses `SKIP LOCKED` and an `ORDER BY`.

## Risks
| Risk | Mitigation |
|---|---|
| SQL typos found late | Every repository method has an integration test |
| Reviewer expects JPA per brief | ADR and OQ-01 make the deviation explicit; hybrid fallback ready |

## Technical justification
The project's value is in showing exactly how duplicates, ordering and crashes are handled. Explicit SQL makes those mechanics inspectable, which serves the brief's goals better than its tool list.
