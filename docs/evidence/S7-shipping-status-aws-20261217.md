# Evidence · ERP shipping status reaches Salesforce on AWS · 17 Dec 2026

**Scope:** UC-04 / MSG-10 (ERP order status to Salesforce, BR-10 forward-only) and FC-44 (last sync time), on the demo stack (`80fb0ce`) and the Developer Edition org. Order SO-000123 from the first order (`S7-first-order-aws-20261217.md`). Synthetic data; Salesforce record IDs shortened (`006…T3QAL`).

## Action

The operator ran a script that, on the Compose host, reads the ERP API key from Parameter Store (never printed) and calls ERPADM-04 `POST /erp/admin/orders/SO-000123/fulfilment {"status":"SHIPPED"}` (SSM Run Command, comment "demo: ship SO-000123").

ERP response, HTTP 200: `status` SHIPPED, `version` 3, reservation R-000077 `CONSUMED` (2 × P-000101), total 2500000 INR minor units.

## Record timeline (API-06 timeline, read through the Sync Monitor controller)

| Time (UTC) | System | Kind | Summary | Status |
|---|---|---|---|---|
| 21:50:51.437 | ERP | INBOX_RECEIVED | `STATUS_CHANGED` sales order SO-000123 | RECEIVED |
| 21:50:51.460 | HUB | INBOX_PROCESSED | order status CONFIRMED → SHIPPED | PROCESSED |
| 21:50:52.320 | SALESFORCE | SF_WRITE | Opportunity: `SB_ERP_Order_Status__c` | SUCCEEDED |
| 21:50:52.585 | SALESFORCE | INBOX_RECEIVED | Opportunity CDC `UPDATE` | RECEIVED |
| 21:50:52.722 | HUB | INBOX_PROCESSED | change written by the hub | ECHO |

## Results

- ERP event to Salesforce write: **0.9 s** (21:50:51.437 → 21:50:52.320).
- The CDC event caused by the hub's own write was recognised as an echo and not sent back to the ERP (`client=SyncBridge`).
- FC-44 on AWS: API-05 for the Opportunity → `lastSyncedAt` `2026-12-16T21:50:52.324587Z` (was `null` before this version); timeline summary: 8 attempts, 0 duplicates blocked, 0 conflicts, 0 repairs.
- Not checked by SOQL: the `SB_ERP_Order_Status__c` value itself; people have no field-level access to `SB_*` fields (see the first-order evidence). The write's success and the record page panel stand in for it.
