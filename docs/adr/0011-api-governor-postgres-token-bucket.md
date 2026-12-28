# ADR-0011 · Salesforce API governor: PostgreSQL-backed token bucket with priority lanes

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | FR-25–FR-27, NFR-08, NFR-09 · ENT-09 · UC-14 · WF-08 |

## Context
The brief requires a "Salesforce API governor: token bucket adapting to remaining-quota headers, batching, Bulk API for backfills, priority lanes so live traffic wins" and names `SfRateGovernor`. It suggests Redis only "when running several hub tasks", otherwise "start with Postgres". A Developer Edition org has a small daily API allocation (about 15,000 requests per rolling 24 hours, to verify in the org), shared with every other client. Salesforce returns `Sforce-Limit-Info: api-usage=<used>/<max>` on REST responses.

## Problem
How do several hub roles (writer, reconciler, backfill, listener's queries) share a fraction of the org's daily API allocation fairly, keep live traffic flowing under pressure, and never cause `REQUEST_LIMIT_EXCEEDED` for the org's other users?

## Decision
1. **Budget:** SyncBridge may use `share` (default 50%) of the org's daily maximum. `salesforce.api_budget` holds one row per lane (`LIVE`, `REPAIR`, `BACKFILL`) with `tokens`, `capacity`, `refill_per_second`, `updated_at`, plus a global row with the last observed `used`/`max` from `Sforce-Limit-Info`.
2. **Acquire:** before each call, a caller runs one `UPDATE … SET tokens = least(capacity, tokens + elapsed × refill) − cost WHERE lane = ? AND <refilled tokens> ≥ cost RETURNING tokens` in its own short transaction. No row → wait (bounded, then back off). Cost is 1 per REST/Composite call; Bulk API 2.0 jobs cost their documented calls (create, upload, close, poll).
3. **Lanes and floors:** refill split LIVE 60%, REPAIR 25%, BACKFILL 15% of the share. When the observed remaining share falls below 20%, only LIVE may acquire; below 5%, all Salesforce writes pause (`sf-write` held) and an alarm fires. On `REQUEST_LIMIT_EXCEEDED` the governor opens for 15 minutes for every lane.
4. **Adaptation:** each response's `Sforce-Limit-Info` updates the global row; the refill rate is recomputed as `(share × max − used_by_org_in_window_estimate) / seconds_left_in_24h_window`, clamped ≥ 0. The hub also counts its own calls in `api_budget` for reporting.
5. **Batching:** writes go through `sf_write_request` and are coalesced per record and batched up to 200 records per Composite sObject Collections call; backfills above 2,000 records use Bulk API 2.0.
6. Redis is not used; if contention on the lane rows exceeds 5% lock wait at measured load, revisit (ADR to supersede).

## Alternatives considered
| Option | Why not chosen |
|---|---|
| In-memory Resilience4j RateLimiter per process | Not shared across processes; cannot see the org-wide quota |
| Redis token bucket | Second datastore; brief says start with Postgres |
| No governor, just retry on limit errors | Burns the org's quota for every other user; exactly the failure the brief names |
| Fixed daily cap counter | Does not prioritise live traffic or adapt to other clients |

## Advantages
- One shared, durable budget across all roles and processes; survives restarts.
- Live traffic keeps flowing when backfills compete.
- Fully testable: the maths is a pure function; the SQL is one statement.

## Disadvantages
- A database round trip per acquisition (~1 ms locally); batching keeps acquisitions low.
- `Sforce-Limit-Info` is only as fresh as the last call; another client can spend quota between calls.

## Consequences
- Every Salesforce call goes through `salesforce.SfRateGovernor`; ArchUnit forbids direct use of the HTTP client elsewhere.
- API-32 exposes lanes, tokens, observed usage and state.

## Risks
| Risk | Mitigation |
|---|---|
| Lane row becomes a hot spot | Acquire in batches (cost = batch size); measure in Slice 7 |
| Org allocation lower than assumed | Read actual max from `/limits` at startup and from headers; configuration never hard-codes the max |
| Clock-based refill drift between processes | Refill uses database time only |

## Technical justification
The brief's honest note — the org's limits cap throughput, not Java — makes the governor the most important scaling component. A database-backed bucket gives cross-process correctness now with the least infrastructure.
