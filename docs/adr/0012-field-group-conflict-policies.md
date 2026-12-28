# ADR-0012 · Field-group conflict policies with three-way comparison

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | FR-11–FR-13, FR-39, BR-07, BR-08 · ENT-05–ENT-07 · UC-07–UC-09 · WF-10 |

## Context
The brief asks for "field-level conflict policies (source of truth, last-writer-wins by timestamp, manual-review)" with a Strategy pattern (`ConflictResolutionStrategy`: `SourceOfTruth`, `LastWriterWins`, `ManualReview`) and a `field_policy` table unique on `(entity, field)`. A shipping address is several fields (street, city, state, postal code, country) that must change together; resolving each field independently can produce an address that neither side ever had.

## Problem
How do we decide, deterministically and explainably, which side wins when Salesforce and the ERP both change shared data, without producing mixed values?

## Decision
1. Policies are defined per **field group**: `field_policy(entity, field_group)` unique, with `fields text[]`, `strategy`, `source_of_truth` (for `SOURCE_OF_TRUTH`), `skew_tolerance_ms` (for `LAST_WRITER_WINS`, default 2,000). The brief's `(entity, field)` is the special case of a one-field group.
2. `sync_record` keeps a **base snapshot** (last agreed canonical values and hash per group). An incoming change from side A is compared three ways: base, A's new value, B's current value (from the sync record's last known B state).
   - Only A changed → apply to B.
   - Both changed to the same value → converge, no write.
   - Both changed differently → apply the strategy: `SOURCE_OF_TRUTH` picks the owner; `LAST_WRITER_WINS` compares source timestamps (Salesforce `LastModifiedDate`/CDC `commitTimestamp`, ERP `updatedAt`) and, if they are within the skew tolerance, escalates to `MANUAL_REVIEW`; `MANUAL_REVIEW` opens a `conflict_case` and writes nothing.
3. Default policies: product and price groups `SOURCE_OF_TRUTH = ERP`; `account.shipping_address` `LAST_WRITER_WINS`; order status `SOURCE_OF_TRUTH = ERP`; `account.name` `SOURCE_OF_TRUTH = SALESFORCE`.
4. Policies are cached by Caffeine for 30 s and changed only by `SB_ADMIN` (API-25), with audit.

## Alternatives considered
| Option | Why not chosen |
|---|---|
| Per-field policies only (brief table as written) | Can mix street from one side with city from the other |
| Two-way comparison (incoming vs current) | Cannot tell "A changed" from "B changed"; overwrites the other side's edit |
| Vector clocks | Neither Salesforce nor the ERP provides them |
| Always manual review | Unusable at any volume |

## Advantages
- No mixed addresses; every decision is explainable (base, both values, rule, timestamps).
- The brief's three strategies remain the Strategy implementations.

## Disadvantages
- Base snapshots must be stored and kept current (more columns in `sync_record`).
- Timestamp-based LWW depends on two systems' clocks; the 2 s tolerance trades automation for safety.

## Consequences
- The conflict resolver is a pure function `(base, incoming, other, policy) → Decision`, tested with jqwik properties (no value lost, symmetric outcomes for symmetric inputs).

## Risks
| Risk | Mitigation |
|---|---|
| ERP clock skew larger than 2 s | Measure skew from event metadata; alarm when median skew > 1 s |
| Salesforce writes are not conditional, so a user edit made while the hub writes is overwritten (FC-50, found 17 Dec 2026) | The side keeps the hub's accepted write and its time; an edit committed before it is judged as concurrent with the change the hub wrote (docs/13 §6.2). Conditional writes (`If-Unmodified-Since`) were rejected: one-second precision, single-record calls only, and a re-read per refusal |
| Many cases open after an outage | Bulk resolution by policy is a future feature ([21](../21-RISK-REGISTER-AND-FUTURE-ROADMAP.md)) |

## Technical justification
Three-way comparison is the minimum information needed to distinguish a one-sided change from a true conflict; grouping fields is the minimum structure needed to keep composite values consistent.
