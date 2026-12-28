# Evidence · First order end to end on AWS and in the org · 17 Dec 2026

**Scope:** UC-02 / WF-03 (order saga) on the demo stack (`c1f805d` on the Compose host, RDS, SQS FIFO) and the Developer Edition org (single currency INR). All data is synthetic. Salesforce record IDs are shortened here (`006…T3QAL`); the org's URL, ID and usernames are not recorded.

## Set-up

| Step | By | Result |
|---|---|---|
| Catalogue | Scheduled reconciliation 21:00:19 UTC, then API-30 repairs | Product2 P-000101/102/103 and standard `PricebookEntry` ₹12,500, ₹1,800, ₹250, created by the integration user (FC-41, FC-43) |
| Account `001…85llQAA` "Demo Pumps Pvt Ltd (synthetic)", Pune shipping address | Anonymous Apex | Hub inbox `PROCESSED`; sync record `PENDING_LINK` (no ERP customer yet, as designed) |
| Opportunity `006…T3QAL`, Prospecting, standard price book, 1 line: SKU-PUMP-100 × 2 at ₹12,500 → Amount ₹25,000 | Anonymous Apex | Hub inbox `SKIPPED` (nothing to send before the win) |
| Stage → Closed Won, 21:26:45 UTC | Lightning UI | Apex published `SB_Order_Submitted__e` |

## Trace (API-36 `/traces/{correlationId}`, read through the Sync Monitor controller)

| Time (UTC) | Kind | Summary | Status |
|---|---|---|---|
| 21:26:46.362 | INBOX_RECEIVED | `ORDER_SUBMITTED` opportunity (platform event) | RECEIVED |
| 21:26:46.471 | SAGA_STARTED | Order saga | STARTED |
| 21:26:47.174 | COMMAND_PUBLISHED | `EnsureCustomer` → `syncbridge-erp-commands.fifo` | PUBLISHED |
| 21:26:47.297 | SAGA_STEP | ENSURE_CUSTOMER attempt 1 | SUCCEEDED |
| 21:26:47.461 / .465 | COMMAND_PUBLISHED | `UpsertCustomerAddress`, `CreateSalesOrder` | PUBLISHED |
| 21:26:47.662 | SAGA_STEP | CREATE_ORDER attempt 1 | SUCCEEDED |
| 21:26:47.744 | COMMAND_PUBLISHED | `ReserveStock` | PUBLISHED |
| 21:26:47.839 | SAGA_STEP | RESERVE_STOCK attempt 1 | SUCCEEDED |
| 21:26:48.015 | COMMAND_PUBLISHED | `ConfirmSalesOrder` | PUBLISHED |
| 21:26:48.062 | SAGA_STEP | CONFIRM_ORDER attempt 1 | SUCCEEDED |
| 21:26:48.248 | INBOX_PROCESSED | ERP `ADDRESS_CHANGED` customer C-000045: `NO_CHANGE` (echo of our own address) | PROCESSED |
| 21:26:48.519 | INBOX_PROCESSED | ERP `STATUS_CHANGED` sales order SO-000123: `CONFIRMED` | PROCESSED |
| 21:26:48.940 | SF_WRITE | Account: `SB_ERP_Customer_Id__c` | SUCCEEDED |
| 21:26:49.673 | SF_WRITE | Opportunity: `SB_ERP_Order_Id__c`, `SB_ERP_Order_Status__c`, `SB_Sync_Status__c`, `SB_Sync_Message__c`, `SB_Last_Synced_At__c`, `SB_Correlation_Id__c` | SUCCEEDED |
| 21:26:49.673 | SAGA_FINISHED | Order saga | COMPLETED |

## Results

- Saga `01a280c0-27ca-794f-9efb-307c2ebfdf43` (API-14): `COMPLETED`, `pivotPassed` true, five steps each `SUCCEEDED` on attempt 1, no error codes. Closed Won to `COMPLETED`: **3.3 s** (event received 21:26:46.362; finished 21:26:49.673).
- Sync record (API-05, `sfId` = the Opportunity): `erpId` SO-000123, `ACTIVE`, no open conflicts, no blocked inbox events.
- Ordering: one command at a time per order key, in the saga's order; the ERP's address echo was recognised and not written back.
- Not checked directly: the mock ERP's own order and stock (`/erp/v1/orders`, `/products`) answer 401 without the ERP API key, which was not used here; the ERP's `STATUS_CHANGED … CONFIRMED` event and the command outcomes stand in for it.
- Found: Salesforce users other than the integration user have no field-level access to the `SB_*` fields (no permission set grants it), so the values above are confirmed by the hub's successful writes and the record page's SyncBridge status panel, not by a SOQL query as an admin.
