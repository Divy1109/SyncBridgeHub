# Console live writes on AWS · 20 Dec 2026

**Where:** `https://<name>.duckdns.org/console/`. The console runs from branch `console-aws` (`f7b70fd` images) in demo mode, and the AWS hub is the only writer.

**Who:** The operator, signed in as the presenter user (admin). 

**Data:** the approved synthetic account `001…85llQAA` "Demo Pumps Pvt Ltd (synthetic)".

**Times:** IST as the console shows them (UTC + 5:30).

## 1. Sale to delivery (UC-01, WF-01)

| Time | Action / observation | Result |
|---|---|---|
| 11:59:38 | Playground **Create order**: 1 × SKU-PUMP-100. The BFF's composite create made draft `006…iZVRQA3` (Prospecting, ₹12,500). The hub's CDC event was skipped (no BR-05/BR-06 field changed) | ✓ |
| 12:00:06 | **Closed Won**. ORDER_SUBMITTED reached the hub, and saga `01a29224-ad4f-741e-8f09-8fb965f0f023` started | ✓ |
| 12:00:08–12:00:10 | EnsureCustomer, CreateSalesOrder (**SO-000325**), ReserveStock and ConfirmSalesOrder, each on attempt 1. SKU-PUMP-100 available stock went from 1800 to 1799 | ✓ |
| 12:00:10 | WRITE_BACK. The hub wrote these fields: | ✓ |
| | Account: `SB_ERP_Customer_Id__c`, `SB_Last_Synced_At__c`, `SB_Sync_Status__c` | |
| | Opportunity: `SB_Correlation_Id__c`, `SB_ERP_Order_Id__c`, `SB_Last_Synced_At__c`, `SB_Sync_Message__c`, `SB_Sync_Status__c` | |
| 12:00:11 | ERP STATUS_CHANGED → CONFIRMED written to Salesforce. The hub's own write came back as CDC and was suppressed as an echo (FR-05) | ✓ |
| 12:00:56 | Mock ERP **Start picking**: CONFIRMED → PICKING written to Salesforce | ✓ |
| 12:01:17 | Mock ERP **Ship**: PICKING → SHIPPED. The reservation was consumed and written to Salesforce | ✓ |
| 12:01:59 | Mock ERP **Deliver**: SHIPPED → DELIVERED written to Salesforce | ✓ |

**Checked in the org with the CLI afterwards:** `006…iZVRQA3` is Closed Won, with `SB_ERP_Order_Id__c` SO-000325, `SB_ERP_Order_Status__c` DELIVERED, `SB_Sync_Status__c` SYNCED and `SB_Last_Synced_At__c` 2026-12-20T06:31:58Z.

From Closed Won to the ERP order confirmed and written back took about 4 s. Each later ERP status reached Salesforce within 1–2 s.

## 2. Resync (API-07): **fails on AWS**

| Time | Action / observation | Result |
|---|---|---|
| 12:03:25 | Hub saga page → Changes → **Resync record** (reason "Live AWS check: resync after delivery (20 Dec)"). The hub preview said "queue a RESYNC inbox event … re-read … on the REPAIR lane … IDEMPOTENT_REPLAY". On confirm, the audit row `RECORD_RESYNC_REQUESTED` was written and inbox event 2488 (RESYNC, HUB_COMMAND) was queued as `NEEDS_FETCH` | ✓ |
| 12:03:26, 12:03:56, 12:04:57 | `GapFetcher`: "gap fetch of opportunity 006…iZVRQA3 failed (SF_VALIDATION)". It retries in 30 s, 1 min, 1 min 30 s and so on | ✗ |

**What is known**
- The hub reads `SELECT Id, StageName, Amount, AccountId, SystemModstamp, LastModifiedById FROM Opportunity WHERE Id = '…'` on the REPAIR lane.
- Run through the CLI as the operator's user, the same query returns the row.
- The integration user has the `Salesforce Integration` license and profile "Minimum Access - API Only Integrations". `SyncBridge_Integration` grants Read, Edit and View All on Opportunity, and read on `Opportunity.Amount`.
- An Account resync passed on AWS on 17 Dec ([evidence](S7-address-sync-aws-20261217.md) §4). This is the first Opportunity resync on AWS.
- `SF_VALIDATION` is the hub's mapping for any other 4xx from Salesforce. The warning logs only the code, not the HTTP status and Salesforce error code that the exception carries, so the cause is not visible.

## 3. Retry and replay

- Nothing on AWS was eligible: all 50 listed sagas are COMPLETED, and the inbox list holds only PROCESSED, SKIPPED and ECHO events. The single dead letter, `01a28256-…`, is already REPLAYED.
- Making a failure on AWS would need the failure controls, which stay off there (faults run only on an isolated ERP). So retry and replay belong to CS4 on the isolated local ERP.
