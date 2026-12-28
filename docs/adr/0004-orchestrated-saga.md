# ADR-0004 · Orchestrated order saga with a pivot step

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | FR-16–FR-19, BR-01–BR-06, UC-01–UC-04 · ENT-10, ENT-11 · WF-03, WF-04, WF-14 |

## Context
A Closed Won Opportunity must become an ERP sales order with reserved stock, and the result must be written back to Salesforce. There is no distributed transaction across Salesforce and the ERP. The brief prescribes an "orchestrated saga with persisted state and compensating actions; stuck sagas surfaced" (§2.6), the State pattern (`SagaState`) and "`@Version` optimistic locking on saga rows" (§2.7).

## Problem
How do we run a multi-step, cross-system business process that survives crashes, ERP outages, duplicate replies and late replies, and that undoes partial work when a later step fails?

## Decision
1. A central `SagaOrchestrator` in module `saga` owns `OrderSaga`. State lives in `saga.saga_instance` (status, current step, context JSON, `version`) and `saga.saga_step_log` (one row per attempt).
2. Steps: S1 ENSURE_CUSTOMER → S2 CREATE_ORDER → S3 RESERVE_STOCK → **S4 CONFIRM_ORDER (pivot)** → S5 WRITE_BACK.
3. Compensations, in reverse order, only before the pivot: C3 RELEASE_STOCK, C2 CANCEL_ORDER, C0 WRITE_BACK_FAILURE (S1 is idempotent and harmless, so it has none).
4. After the pivot the saga only moves forward: S5 is retried; if it fails permanently the saga goes `NEEDS_ATTENTION`.
5. Each step transition is one transaction: record the step result, advance state with an optimistic version check (`WHERE version = ?`), append the next command to the outbox.
6. A step has a deadline (default 15 min); `SagaTimeoutSweeper` moves overdue sagas to `NEEDS_ATTENTION` and alerts. Operators may retry a step or force compensation before the pivot (FR-19).
7. Late replies for a step that is no longer current are logged and ignored.

Statuses: `STARTED`, `RUNNING`, `COMPENSATING`, `COMPLETED`, `COMPENSATED`, `NEEDS_ATTENTION`.

## Alternatives considered
| Option | Why not chosen |
|---|---|
| Choreography (each system reacts to the other's events) | State spread over two systems and queues; no single place to see or fix a stuck order; compensation logic scattered |
| Two-phase commit | Not available across Salesforce and an HTTP ERP |
| Workflow engine (Temporal, Camunda) | Extra servers and cost; hides the mechanics the project exists to show |
| Spring State Machine | Heavy dependency for five steps; table-driven transitions are easier to test exhaustively |

## Advantages
- One table answers "where is this order?" (FR-32, API-12).
- Compensation order and the pivot rule live in one class and are unit-testable without infrastructure.
- Crash-safe: the only state is in PostgreSQL and SQS.

## Disadvantages
- The orchestrator is a central dependency of the order flow.
- More persistence code than choreography.
- Compensation is semantic (cancel, release), not a true rollback; the ERP keeps cancelled orders.

## Consequences
- Every ERP command used by the saga must be idempotent on its command ID.
- The ERP must expose cancellation and reservation release (ERPAPI-09, ERPAPI-10).
- Salesforce sees `PENDING → SYNCED | FAILED | NEEDS_ATTENTION` ([06 §7](../06-FUNCTIONAL-SPECIFICATION.md#7-salesforce-visible-statuses)).

## Risks
| Risk | Mitigation |
|---|---|
| Two consumers handle replies for the same saga concurrently | Optimistic version check; loser re-reads and retries (≤ 3) |
| Compensation itself fails | Retries via SQS; after DLQ the saga goes `NEEDS_ATTENTION` with alarm |
| Reservation never released because the ERP lost it | Reconciliation compares reservations for compensated orders (FR-28) |

## Technical justification
The order flow has a clear pivot (confirmation) after which undoing is a business decision, not a technical one. Orchestration keeps that rule explicit and testable, which matches the brief's "persisted state and compensating actions; stuck sagas surfaced".
