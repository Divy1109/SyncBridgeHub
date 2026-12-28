# Evidence · Out-of-stock order compensated on AWS · 17 Dec 2026

**Scope:** UC-02 (FR-17, FR-18, FR-25) on the demo stack (`9579874`) and the Developer Edition org. The ERP seed holds 6 × `SKU-SEAL-005` (P-000103), and none had been ordered before. Synthetic data; Salesforce record IDs shortened.

## Action

1. I created the Opportunity "Demo order: 10 seals, out of stock (synthetic)" (`006…QMQDQA5`) by anonymous Apex:
   - Account `001…85llQAA`, already linked to C-000045.
   - Standard price book, one line: 10 × Mechanical seal 5 at ₹250, amount ₹2,500.
   - Stage Prospecting.
2. The operator set the stage to **Closed Won** in Lightning.

## Trace (API-21, correlation `3504665f-…`)

| Time (UTC) | Kind | Summary | Status |
|---|---|---|---|
| 04:35:11.016 | INBOX_RECEIVED | `ORDER_SUBMITTED` (platform event) | RECEIVED |
| 04:35:11.030 | SAGA_STARTED | Order saga | STARTED |
| 04:35:13.111 | SAGA_STEP | ENSURE_CUSTOMER attempt 1 | SUCCEEDED |
| 04:35:13.446 | SAGA_STEP | CREATE_ORDER attempt 1 (SO-000124) | SUCCEEDED |
| 04:35:13.654 | SAGA_STEP | RESERVE_STOCK attempt 1: `ERP_OUT_OF_STOCK` | FAILED_PERMANENT |
| 04:35:13.733 | SF_WRITE | Account: `SB_ERP_Customer_Id__c`, `SB_Last_Synced_At__c`, `SB_Sync_Status__c` | SUCCEEDED |
| 04:35:13.909 | SAGA_STEP | CANCEL_ORDER attempt 1 | SUCCEEDED |
| 04:35:14.191 | INBOX_PROCESSED | ERP `STATUS_CHANGED` SO-000124 → CANCELLED | PROCESSED |
| 04:35:14.689 | SAGA_FINISHED | Order saga compensated | COMPENSATED |
| 04:35:14.689 | SF_WRITE | Opportunity: `SB_Correlation_Id__c`, `SB_ERP_Order_Status__c`, `SB_Last_Synced_At__c`, `SB_Sync_Message__c`, `SB_Sync_Status__c` | SUCCEEDED |

## Results

- **Saga (API-11):**
  - Status `COMPENSATED`, `pivotPassed` false.
  - `failureReason`: `ERP_OUT_OF_STOCK: Insufficient stock for SKU-SEAL-005 (requested 10, available 6)`.
  - Took 3.7 s from the platform event to the end of compensation.
- **Opportunity (SOQL, 04:35:49 UTC):**
  - Stage Closed Won.
  - `SB_Sync_Status__c` FAILED.
  - `SB_Sync_Message__c`: "Insufficient stock for SKU-SEAL-005 (requested 10, available 6). ERP order SO-000124 cancelled." This is the docs/13 §3.4 wording.
  - `SB_ERP_Order_Status__c` CANCELLED; `SB_Last_Synced_At__c` 04:35:14.
- **Compensation order:** no reservation existed, so nothing was released; the order was cancelled before the pivot (INV-04).
- **Observation:** `SB_ERP_Order_Id__c` stays empty on a compensated order. The message names SO-000124, and UC-02 does not ask for the ID to be written back.
- **Not covered:** the case where the cancellation itself fails repeatedly (saga `NEEDS_ATTENTION`). That is covered by `OrderSagaIT` and TS-119 locally.
