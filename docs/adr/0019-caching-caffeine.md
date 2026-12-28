# ADR-0019 · In-process caching with Caffeine; Redis deferred

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | FR-12, FR-33, FR-39 · ADR-0011 · [15](../15-SCALABILITY-AND-RELIABILITY.md) |

## Context
The brief says "Caching: Caffeine for field policies and transformer config; Redis only if you scale to several hub tasks". Several values are read on every event and change rarely.

## Problem
Which data may be cached, where, and for how long, without ever letting a cache decide a correctness-critical outcome?

## Decision
| Cache | Key | TTL / size | Invalidation |
|---|---|---|---|
| Field policies | `(entity, field_group)` | 30 s, ≤ 200 | TTL; immediate local evict on API-25 in the same process |
| Transformer config / mapping | entity | 5 min, ≤ 50 | TTL; restart on deploy |
| Avro schemas | Pub/Sub schema ID | no expiry, ≤ 500 | Never (schema IDs are immutable) |
| Flow states | flow ID | 2 s, ≤ 20 | TTL |
| ops-api verification certificates | key ID / fingerprint | 10 min, ≤ 4 | TTL |
| Salesforce access token | single | until 401 or 60 min | On 401 |
| Product ID map (SKU → ERP product ID) for order validation | SKU | 5 min, ≤ 10,000 | TTL; a miss reads the database |

**Never cached:** leases, governor tokens, saga state, inbox/outbox status, sync record versions — anything used for concurrency or ordering decisions is read from PostgreSQL inside the deciding transaction.

## Alternatives considered
| Option | Why not chosen |
|---|---|
| Redis | Second datastore; not needed for one to three processes; brief defers it |
| No caching | Policy and flow reads on every event add avoidable queries (~3 per event) |
| Spring `@Cacheable` with a generic manager everywhere | Hides TTLs; we want explicit, reviewed cache definitions |

## Advantages
- Fewer database reads on hot paths; no extra infrastructure.

## Disadvantages
- Cross-process staleness up to the TTL (e.g. a policy change reaches other processes within 30 s; AC in FR-12 allows 60 s).

## Consequences
- Cache hit/miss metrics exist locally; only the policy cache hit ratio is exported to CloudWatch.

## Risks
| Risk | Mitigation |
|---|---|
| Someone caches a correctness-critical value | "Never cached" list is part of the review checklist ([18](../18-PROJECT-STRUCTURE-AND-STANDARDS.md)) |

## Technical justification
Short TTL caches on rarely changing configuration remove most repeated reads; keeping all concurrency state in the database preserves the correctness arguments made in ADR-0002, ADR-0007 and ADR-0011.
