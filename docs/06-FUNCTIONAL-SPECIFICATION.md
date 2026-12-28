# 06 · Functional Specification

**Status:** v0.1.1 · 14 Dec 2026
**Owner role:** Technical product manager with the principal architect · **Source of truth for:** use cases, user journeys, business rules, flows and kill switches, Salesforce-visible statuses and the LWC console behaviour
**Related:** [05 requirements](05-PRODUCT-REQUIREMENTS.md) · [13 workflows](13-BUSINESS-LOGIC-AND-WORKFLOWS.md) (internal mechanics) · [11 API](11-API-SPECIFICATION.md)

This document says **what** happens from the users' point of view. How components make it happen is in [13](13-BUSINESS-LOGIC-AND-WORKFLOWS.md).

## 1. Worked example used throughout

Account **Northwind Traders** (invented). Opportunity **"Northwind – pump order"** with two lines: 10 × `SKU-PUMP-100` at ₹12,500.00 and 4 × `SKU-VALVE-020` at ₹1,800.00, total ₹1,32,200.00 (13,220,000 paise). The ERP calls the order `SO-000123`. All data is synthetic (brief §0).

## 2. Use case catalogue

| ID | Use case | Primary actor | Requirements |
|---|---|---|---|
| UC-01 | Closed Won Opportunity becomes an ERP order | Sales user | FR-01, 02, 08, 09, 16, 17, 20, 21, 25, 35, 40 |
| UC-02 | Out of stock: the order is compensated | System | FR-17, 18, 25 |
| UC-03 | ERP outage during an order | System | FR-19, 22, 23 |
| UC-04 | Hub crashes mid-saga | System | FR-02, 17, 20, 21 |
| UC-05 | Fulfilment status reaches Salesforce | ERP user | FR-15, 24, 25 |
| UC-06 | Product and price master reach Salesforce | ERP user | FR-14, 24, 25, 26 |
| UC-07 | Address edited in Salesforce reaches the ERP | Sales user | FR-05, 11, 12, 20 |
| UC-08 | Address edited in the ERP reaches Salesforce | ERP user | FR-11, 12, 24, 25 |
| UC-09 | Both sides edit the address at once | Sales user + ERP user, then operator | FR-12, 13 |
| UC-10 | Hub down longer than the replay window | System, then operator | FR-03, 04, 28 |
| UC-11 | Operator inspects and replays a DLQ message | Operator | FR-23, 36, 37 |
| UC-12 | Operator pauses and resumes a flow | Operator | FR-33, 34 |
| UC-13 | Reconciliation finds and repairs drift | System / operator | FR-28, 29, 30 |
| UC-14 | Salesforce API quota nearly exhausted | System | FR-25, 26, 27 |
| UC-15 | Support traces a record by correlation ID | Viewer | FR-32, 35, 37 |
| UC-16 | Duplicate and out-of-order ERP events | System | FR-10, 21, 24 |

## 3. Use case specifications

Each use case lists only what differs from the general rules in §6.

### UC-01 · Closed Won Opportunity becomes an ERP order
- **Objective:** one confirmed ERP order per won Opportunity, visible in Salesforce.
- **Trigger:** Priya sets Stage = Closed Won and saves.
- **Preconditions:** each line's Product2 has `SB_ERP_Product_Id__c`; the Account has a shipping address; kill switch on; flows `inbox-processing`, `order-saga`, `erp-dispatch`, `sf-write` running.
- **Main flow:**
  1. Apex sets `SB_Sync_Status__c = PENDING` and, after commit, publishes `SB_Order_Submitted__e` with a correlation ID and a snapshot of the Opportunity, its lines and the Account.
  2. The hub stores the event in its inbox and checkpoints it.
  3. The hub starts the order saga for the Opportunity.
  4. The ERP customer for Northwind Traders is found or created (keyed by the Salesforce Account ID).
  5. The ERP creates `SO-000123` for 13,220,000 paise.
  6. The ERP reserves 10 × `SKU-PUMP-100` and 4 × `SKU-VALVE-020`.
  7. The ERP confirms `SO-000123`.
  8. The hub writes `SB_ERP_Order_Id__c = SO-000123`, `SB_ERP_Order_Status__c = CONFIRMED`, `SB_Sync_Status__c = SYNCED`, `SB_Correlation_Id__c`, `SB_Last_Synced_At__c` to the Opportunity, and `SB_ERP_Customer_Id__c` to the Account if new.
- **Alternative flows:** A1 customer already exists → step 4 returns the existing ID. A2 the same order event arrives twice → second is a duplicate; nothing else happens. A3 the Opportunity is edited again after Closed Won (e.g. description) → no new saga (BR-01).
- **Exception flows:** E1 a line's product has no ERP ID → saga fails validation before any ERP call; Salesforce shows `FAILED` with "Product SKU-… is not mapped to the ERP". E2 out of stock → UC-02. E3 ERP unavailable → UC-03. E4 write-back rejected by a Salesforce validation rule → write request fails permanently, saga `NEEDS_ATTENTION`, alarm.
- **Postconditions:** saga `COMPLETED`; one ERP order; one reservation consumed by confirmation.
- **Components:** CMP-13, 02, 03, 04, 05, 11, 06, 12, 07, 10.
- **Acceptance:** demo step 2 (brief §2.12) completes with status visible in Salesforce within 60 s *(proposed)*.

### UC-02 · Out of stock: the order is compensated
- **Precondition:** a variant of the worked example in which the ERP holds only 6 units of `SKU-PUMP-100` (the seed in [17 §3](17-TESTING-STRATEGY.md#3-test-data) holds 50; the automated proof FC-19 uses `SKU-SEAL-005`, which holds 6).
- **Trigger:** step 6 of UC-01 (ERPAPI-07) returns `409 out-of-stock` with the shortages (in the demo, stock is first lowered to 6 with ERPADM-07; no fault rule is needed because a shortage is a business answer, not a fault).
- **Main flow:** the saga releases nothing (no reservation), cancels `SO-000123`, writes `SB_Sync_Status__c = FAILED` and `SB_Sync_Message__c = "Insufficient stock for SKU-PUMP-100 (requested 10, available 6). ERP order SO-000123 cancelled."`.
- **Exception:** cancellation itself fails repeatedly → saga `NEEDS_ATTENTION`; the order remains CREATED in the ERP and the operator sees it in the Sagas tab.
- **Postconditions:** saga `COMPENSATED`; ERP order `CANCELLED`.

### UC-03 · ERP outage during an order
- **Trigger:** the ERP returns 500s or times out (fault rule or stopped container).
- **Main flow:** retries inside the call, then SQS redelivery with backoff; after 50% failures in 20 calls the circuit opens and the ERP adapter stops receiving; commands wait in the queue; the Overview tab shows "ERP circuit OPEN". When the ERP recovers, the half-open trial succeeds, receiving resumes, and sagas continue in order.
- **Exception:** an outage longer than the saga step timeout makes sagas "stuck" in the UI but not failed; they resume on recovery. An outage longer than 14 days (SQS retention) is out of scope; reconciliation would find the missing orders.
- **Postconditions:** no DLQ entries for transient errors; all sagas complete after recovery.

### UC-04 · Hub crashes mid-saga
- **Trigger:** `kill -9` of the hub at any point (demo step 3).
- **Main flow:** on restart the listener resumes from its checkpoint, the relay re-sends any unmarked outbox rows, SQS redelivers in-flight commands after their visibility timeout, the ERP replays responses for repeated `Idempotency-Key`s, and the saga continues.
- **Postconditions:** one ERP order, saga `COMPLETED`; the timeline shows the repeated attempts.

### UC-05 · Fulfilment status reaches Salesforce
- **Trigger:** Kiran marks `SO-000123` SHIPPED in the mock ERP.
- **Main flow:** the ERP publishes `SalesOrderStatusChanged(v4, SHIPPED)`; the hub updates `SB_ERP_Order_Status__c = SHIPPED`.
- **Alternative:** DELIVERED arrives before SHIPPED → DELIVERED applied, SHIPPED discarded as stale (BR-10).

### UC-06 · Product and price master reach Salesforce
- **Trigger:** a product is created or a list price changes in the ERP.
- **Main flow:** the hub upserts `Product2` (by `SB_ERP_Product_Id__c`, ProductCode = SKU, Name, IsActive) and the standard price book entry in batches (LIVE lane for single changes, BACKFILL lane for bulk loads).
- **Exception:** a Salesforce edit to `Product2.Name` is overwritten on the next ERP change and reported by reconciliation (ERP owns the field, BR-07).

### UC-07 · Address edited in Salesforce reaches the ERP
- **Trigger:** Priya changes Northwind's shipping street.
- **Main flow:** CDC delivers the changed address fields; the hub merges them with the stored snapshot, checks that only Salesforce changed the group since the last sync, and sends `UpsertCustomerAddress` to the ERP with `If-Match` = the ERP version it last saw.
- **Exception:** the ERP answers `412 Precondition Failed` (it changed meanwhile) → treated as a concurrent edit → UC-09.

### UC-08 · Address edited in the ERP reaches Salesforce
- **Trigger:** Kiran edits the customer address in the ERP.
- **Main flow:** `CustomerAddressChanged(v7)` → three-way check → Account shipping fields upserted; the resulting CDC echo is suppressed (FR-05).

### UC-09 · Both sides edit the address at once
- **Trigger:** Priya and Kiran edit the address within one second (demo step 4).
- **Main flow:** the second event to be processed finds that both sides differ from the base snapshot. Policy `LAST_WRITER_WINS` with 2 s tolerance treats them as concurrent, so a conflict case opens, both values are shown in the Conflicts tab, and nothing is written. The owner picks "ERP value" with reason "Customer phoned the warehouse"; the hub writes it to Salesforce and closes the case.
- **Alternative:** edits 30 s apart → later writer wins automatically; the decision is recorded on the sync record's timeline.

### UC-10 · Hub down longer than the replay window
- **Trigger:** the hub is stopped for more than 72 hours, or the stored replay ID is rejected.
- **Main flow:** at startup the listener's resubscribe fails for the stored replay ID; it opens a backfill run from the last good commit time minus 5 minutes, resubscribes from LATEST, queries Account and Opportunity by `SystemModstamp`, and feeds snapshots through the normal pipeline. Closed Won Opportunities without a saga are started by the order rule in reconciliation (FR-34 path).
- **Postconditions:** the backfill run is `COMPLETED` with counts; the Overview tab shows the gap window; reconciliation the next night reports zero drift.

### UC-11 · Operator inspects and replays a DLQ message
- **Main flow:** the operator opens DLQ, filters by queue, sees `UpsertCustomerAddress` failed 10 times with "ERP 500", checks the ERP is healthy, clicks Replay with reason; the message is re-enqueued; status becomes `REPLAYED`, then the record's timeline shows it applied.
- **Alternative:** the record has moved on → status `REPLAYED_STALE` with explanation. **Admin alternative:** Discard with reason.

### UC-12 · Operator pauses and resumes a flow
- **Main flow:** the operator pauses `erp-dispatch` before ERP maintenance; Overview shows PAUSED with reason and who paused it; commands accumulate in SQS; resume drains them in group order.

### UC-13 · Reconciliation finds and repairs drift
- **Main flow:** at 21:00 UTC (02:30 IST) the reconciler compares Accounts, Opportunities with ERP orders, Products and Prices; diffs on ERP-owned fields are auto-repaired; ambiguous diffs wait for an operator; the drift report shows counts by type.
- **Exception:** a record edited during the run is skipped as in flight and re-checked next run.

### UC-14 · Salesforce API quota nearly exhausted
- **Main flow:** another integration consumes the org's API calls; at 80% of SyncBridge's share used, BACKFILL and REPAIR lanes stop; LIVE writes continue and coalesce; at 95% all writes pause; the Overview shows "API budget: paused" and an alarm fires. When usage falls in the rolling window, lanes resume.

### UC-15 · Support traces a record by correlation ID
- **Main flow:** Meera opens the Opportunity's Sync Monitor record view (or pastes the correlation ID); the timeline lists inbox receipt, saga steps, outbox sends, ERP responses, Salesforce writes, with times and outcomes. Address values are masked for the viewer role. The record view is backed by the record timeline (API-36, the \"Sync Passport\", FR-43): it joins every correlation ID the record has had (the order, later fulfilment updates, conflicts, repairs) and shows attempts and duplicates blocked.

### UC-16 · Duplicate and out-of-order ERP events
- **Main flow:** with the `duplicate-events` and `reorder-events` faults on, the ERP publishes each event twice with different SQS deduplication IDs and sometimes swaps neighbours; the hub applies each event once and never regresses a version.

## 4. End-to-end user journeys

```mermaid
journey
    title J1 · From won deal to delivered order
    section Sales
      Close Opportunity as Won: 5: Priya
      See "Pending" then "Synced" with ERP order number: 4: Priya
    section ERP
      Pick, ship and deliver SO-000123: 3: Kiran
    section Sales
      See ERP status SHIPPED then DELIVERED on the Opportunity: 4: Priya
```

**J2 · "Why hasn't my order synced?"** Meera opens the Sync Monitor → Records → searches the Opportunity → sees saga at RESERVE_STOCK, ERP circuit OPEN since 10:42 → tells Priya the ERP is down and the order will continue automatically.

**J3 · Recovering after a weekend outage.** The owner sees the "listener gap" alarm → Overview shows a backfill run in progress with counts → after completion opens Reconciliation → runs an on-demand reconciliation → two `FIELD_MISMATCH` diffs on prices auto-repaired, one address conflict waiting → resolves it.

## 5. Flows and kill switches

| Flow ID | What it controls | Effect of PAUSED | Who may pause |
|---|---|---|---|
| `inbox-processing` | Applying inbox events (all sources) | Events keep arriving and are checkpointed; nothing is applied | Operator |
| `order-saga` | Starting and advancing order sagas | New sagas wait in `STARTED`; running sagas hold at their next step | Operator |
| `erp-dispatch` | ERP adapter receiving commands | Commands accumulate in SQS (14-day retention) | Operator |
| `erp-event-intake` | Receiving ERP events | Events accumulate in SQS | Operator |
| `sf-write` | All Salesforce writes | Write requests accumulate and coalesce | Operator |
| `reconciliation-repair` | Automatic repairs | Diffs recorded, not repaired | Operator |
| `backfill` | Running backfill queries | Backfill runs wait | Operator |
| Salesforce kill switch | Apex order publisher (`SB_Integration_Setting__mdt.Order_Events_Enabled__c`) | No order events published; reconciliation starts missed sagas when turned back on | Salesforce admin |

Pub/Sub ingestion has no pause switch on purpose: pausing it would consume the 72-hour retention window. To stop it, scale the listener role to zero (runbook RB-05 in [16](16-OBSERVABILITY-AND-OPERATIONS.md#7-runbooks)).

## 6. Business rules

| ID | Rule |
|---|---|
| BR-01 | A saga starts only on a transition into Closed Won (`IsWon` false → true) and at most once per Opportunity, ever |
| BR-02 | An order needs at least one line; every line's product must have an ERP product ID; quantity is a whole number ≥ 1. Otherwise the saga fails validation without calling the ERP |
| BR-03 | Money is carried as integer minor units with an ISO 4217 currency (the Opportunity's currency); unit price × quantity is computed in minor units, no floating point |
| BR-04 | The ERP customer is keyed by the Salesforce Account ID; the order carries the Account's shipping address as of the snapshot |
| BR-05 | Moving a Closed Won Opportunity to another stage after its saga started opens an `ORDER_STATE_CONFLICT` case; nothing is cancelled automatically in v1 |
| BR-06 | Amount or line changes after Closed Won are not sent to the ERP in v1; they open an `ORDER_AMENDMENT_UNSUPPORTED` case for visibility |
| BR-07 | Product (name, SKU, active flag) and list price are ERP-owned (`SOURCE_OF_TRUTH = ERP`) |
| BR-08 | The shipping address group defaults to `LAST_WRITER_WINS` with a 2-second concurrency tolerance; concurrent edits go to manual review |
| BR-09 | Deletions are not propagated as deletes: a deleted Account marks its sync record `SF_DELETED` and is reported; a discontinued ERP product sets `Product2.IsActive = false` |
| BR-10 | ERP order status only moves forward (CREATED < CONFIRMED < PICKING < SHIPPED < DELIVERED; CANCELLED terminal); the version check decides, and a lower rank after a higher one is logged as stale |
| BR-11 | Mock ERP reservations do not expire in v1 (documented simplification, [ASM-17](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md#asm-17)) |
| BR-12 | The hub never writes `SB_Sync_Status__c = PENDING`; Apex sets it in the before-update trigger to save an API call |

## 7. Salesforce-visible statuses

| Field | Values | Written by | Meaning |
|---|---|---|---|
| `Opportunity.SB_Sync_Status__c` | `PENDING` | Apex (before update) | Order event will be published after commit |
| | `SYNCED` | Hub (S5) | ERP order confirmed |
| | `FAILED` | Hub (C0) | Compensated; reason in `SB_Sync_Message__c` |
| | `NEEDS_ATTENTION` | Hub | Stuck or compensation failed; an operator is needed |
| `Opportunity.SB_ERP_Order_Status__c` | `CONFIRMED`, `PICKING`, `SHIPPED`, `DELIVERED`, `CANCELLED` | Hub | Mirror of ERP status |
| `Opportunity.SB_ERP_Order_Id__c` | e.g. `SO-000123` | Hub | External ID of the ERP order |
| `Account.SB_ERP_Customer_Id__c` | e.g. `C-000045` | Hub | External ID of the ERP customer |
| `*.SB_Correlation_Id__c` | UUID | Apex / hub | Last correlation ID that touched the record |
| `*.SB_Last_Synced_At__c` | datetime | Hub | Last successful hub write |

## 8. LWC Sync Monitor behaviour

| Tab | Shows | Actions (role) |
|---|---|---|
| Overview | Flow states, listener lag per channel, backlogs and oldest ages, DLQ count, open conflicts, stuck sagas, API budget and lane state, last reconciliation | Pause/resume flow (operator) |
| Records | Search by Salesforce ID, ERP ID or correlation ID; sync record with timeline (API-33) | Resync (operator); retry/skip blocked inbox event (operator) |
| Sagas | Filter by status and stuck; step log with attempts and errors | Retry step, force compensation before pivot (operator) |
| DLQ | Messages by queue and status; masked payload for viewers | Replay (operator), discard (admin) |
| Conflicts | Open cases with base, Salesforce and ERP values | Resolve (operator) |
| Reconciliation | Runs, counts by diff type, diffs | Run now (operator), repair or dismiss diff (operator) |

All actions ask for a reason (10–500 characters), send an `Idempotency-Key` generated per click, and re-read the resource after the call. A record page component (`syncRecordStatus`) on Account and Opportunity layouts shows the sync status and links to the timeline.
