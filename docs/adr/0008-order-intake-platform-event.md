# ADR-0008 · Order intake through an Apex-published platform event

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | FR-16, FR-34, FR-40, BR-01, BR-12 · MSG-22 · UC-01 · [12 §2](../12-INTEGRATION-DESIGN.md) |

## Context
The order saga starts when an Opportunity becomes Closed Won. The brief lists CDC, platform events and Apex. An `OpportunityChangeEvent` carries only changed fields, not line items; subscribing to `OpportunityLineItem` CDC as well would use one more of the five Developer Edition CDC entity selections and force the hub to assemble an order from separately ordered events. Every query the hub makes to fetch a full order also spends API calls.

## Problem
How does the hub learn about a newly won order with a consistent snapshot of header and lines, exactly once per Opportunity, without extra API calls?

## Decision
1. Apex `OpportunityTrigger` → `OpportunityTriggerHandler` (bulk-safe):
   - **before update:** for records whose `IsWon` changes false → true, set `SB_Sync_Status__c = PENDING` and a new `SB_Correlation_Id__c` (UUID);
   - **after update:** load line items for all such Opportunities in one SOQL query and publish one `SB_Order_Submitted__e` per Opportunity in one `EventBus.publish` call. The event is defined with **Publish After Commit** behaviour, so a rolled-back transaction publishes nothing.
2. The event carries: `Opportunity_Id__c`, `Account_Id__c`, `Correlation_Id__c`, `Snapshot_Json__c` (header, account billing/shipping address, lines with `ProductCode`, `SB_ERP_Product_Id__c`, quantity, unit price in minor units, currency), `Schema_Version__c`.
3. Kill switch: `SB_Integration_Setting__mdt.Order_Events_Enabled__c`; when false, Apex still sets `PENDING` but publishes nothing; reconciliation later finds Closed Won Opportunities without a saga (FR-34).
4. CDC on Opportunity remains subscribed for post-win changes (BR-05, BR-06) and for reconciliation; CDC on Account feeds address sync.
5. The hub dedupes by business key (`saga_type`, `sf_opportunity_id`), not only by event ID (FR-16).

## Alternatives considered
| Option | Why not chosen |
|---|---|
| CDC on Opportunity + OpportunityLineItem | Two event streams to join; uses a CDC entity slot; no atomic snapshot |
| CDC on Opportunity + REST query for lines | One or two API calls per order; reads may see a later state than the win |
| Apex callout to the hub | Synchronous coupling to hub uptime; callouts not allowed after DML in the same transaction without async Apex |
| Flow-published platform event | Possible, but Apex gives bulk-safety and unit tests the brief asks for (Apex tests for publishers and triggers) |

## Advantages
- One event = one consistent order snapshot taken in the winning transaction.
- No extra API calls for intake; publishing is not counted against REST API calls.
- Correlation ID starts in Salesforce, so the whole trace begins at the user's click.

## Disadvantages
- Business logic in Apex (snapshot building) must stay in sync with the hub's canonical order schema (`Schema_Version__c`).
- High-volume platform event deliveries share the Developer Edition's 10,000-per-24-hour delivery allocation with CDC.
- Snapshot size is bounded by the platform event Long Text Area limit (131,072 characters, to verify in the org) — a few hundred lines; larger orders fail validation in Apex with a clear message.

## Consequences
- Apex tests cover bulk transitions (200 records), the kill switch and rollback (no publish).
- The hub validates `Schema_Version__c` and quarantines unknown versions.

## Risks
| Risk | Mitigation |
|---|---|
| Event published but hub misses it beyond 72 h | Gap detection + reconciliation rule "Closed Won without saga" (FR-04, FR-34) |
| Admin disables the trigger by mistake | Reconciliation reports Opportunities stuck in `PENDING` > 15 min |
| Snapshot and Opportunity diverge later (amendment) | BR-06: amendments open a visible case, not silent changes |

## Technical justification
The order snapshot must be consistent at the moment of winning; only code running inside that Salesforce transaction can capture it without extra reads, and publish-after-commit guarantees there is no event for a rolled-back win.
