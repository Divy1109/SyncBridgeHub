# Evidence · Shipping address both ways on AWS · 17 Dec 2026

**Scope:** UC-07 (Salesforce → ERP, MSG-07 with `If-Match`) and UC-08 (ERP → Salesforce, MSG-11), FR-05 echo suppression, API-07 resync, and live checks of FC-45, FC-47, FC-48 and FC-49. Demo stack, then `5599df1` (FC-47), then `9579874` (FC-48, FC-49). Developer Edition org. Account `001…85llQAA` linked to ERP customer C-000045. Synthetic data; record IDs shortened.

## 1. First Salesforce edit: not synchronised (FC-47 found)

At 03:42:13 UTC an anonymous Apex update, run as an admin user, changed the Account's `ShippingStreet` to "45 Demo Logistics Park" and `ShippingPostalCode` to 411014.

The hub received the CDC event 2 s later and noted "no synchronised field group changed". The stored payload (API-08 `?include=payload`) showed why:
- `changedFields` was `["0xC00000","5-0x09"]`, bitmaps rather than field names.
- `ShippingAddress` held only `Street` and `PostalCode`; every other part was null.

Fixed in `5599df1` (FC-47).

## 2. Salesforce → ERP after the fix (`5599df1`)

At 04:01:31 UTC the street was changed to "46 Demo Logistics Park".

| Time (UTC) | System | Kind | Summary | Status |
|---|---|---|---|---|
| 04:01:34.938 | SALESFORCE | INBOX_RECEIVED | Account CDC `UPDATE` | RECEIVED |
| 04:01:34.966 | HUB | INBOX_PROCESSED | `shipping_address` APPLIED: only SALESFORCE changed since the base | PROCESSED |
| 04:01:35.879 | HUB | COMMAND_PUBLISHED | UpsertCustomerAddress → `syncbridge-erp-commands.fifo` | PUBLISHED |
| 04:01:36.683 | ERP | INBOX_RECEIVED | `ADDRESS_CHANGED` customer C-000045 | RECEIVED |
| 04:01:36.767 | HUB | INBOX_PROCESSED | same value as last seen on ERP | ECHO |

- The stored changed fields were now `["LastModifiedDate","ShippingAddress.Street"]`.
- The ERP's address event: street "46 Demo Logistics Park", city Pune, country IN, all filled in from the hub's last known value.
- Two problems remained:
  - The postal code was still 411001, because the first edit had been dropped.
  - The state was `IN_MH`. The Account `CREATE` event of 16 Dec carried `StateCode` `IN_MH`, while SOQL returns `MH` (FC-49).

## 3. The rollout smoke check and the lag alarm (FC-48 found)

Both rollouts (`5599df1`, `9579874`) built, migrated and restarted the stack. Each smoke check then failed on one alarm: `ALR-04-listener-lag-warn-event-SB_Order_Submitted__e`, in ALARM since 22:28 UTC on 16 Dec.

- The lag gauge had been measuring the time since the last order event. It read 24,626 s at 04:17 UTC.
- After `9579874`, the first keep-alive brought it to 38 s (04:18 UTC).
- The alarm went from ALARM to OK at 04:23:03 UTC; no alarm was firing after that.

## 4. Resync (API-07, after `9579874`)

`POST /sync-records/{id}/resync` with `{"direction":"SF_TO_ERP"}` returned `202`, inbox event 16, status `NEEDS_FETCH`.

| Time (UTC) | System | Kind | Summary | Status |
|---|---|---|---|---|
| 04:20:04.016 | HUB | INBOX_PROCESSED | RESYNC fetched as `SF_BACKFILL` snapshot | SKIPPED |
| 04:20:04.231 | HUB | INBOX_PROCESSED | `shipping_address` APPLIED: only SALESFORCE changed since the base | PROCESSED |
| 04:20:04.702 | HUB | COMMAND_PUBLISHED | UpsertCustomerAddress | PUBLISHED |
| 04:20:05.527 | ERP | INBOX_RECEIVED | `ADDRESS_CHANGED` customer C-000045 | RECEIVED |
| 04:20:05.567 | HUB | INBOX_PROCESSED | same value as last seen on ERP | ECHO |

The ERP's address event, version 4: "46 Demo Logistics Park, Pune, MH 411014, IN". It now matches Salesforce.

## 5. ERP → Salesforce

The operator ran a script that, on the Compose host, reads the ERP API key from Parameter Store (never printed) and calls ERPADM-05 `PATCH /erp/admin/customers/C-000045` with "8 Demo Warehouse Road, Pune, MH 411019, IN". The ERP answered HTTP 200, version 5.

| Time (UTC) | System | Kind | Summary | Status |
|---|---|---|---|---|
| 04:21:58.629 | ERP | INBOX_RECEIVED | `ADDRESS_CHANGED` customer C-000045 | RECEIVED |
| 04:21:58.738 | HUB | INBOX_PROCESSED | `shipping_address` APPLIED: only ERP changed since the base | PROCESSED |
| 04:21:59.685 | SALESFORCE | SF_WRITE | Account: `SB_Last_Synced_At__c`, `SB_Sync_Status__c`, `ShippingCity`, `ShippingCountryCode`, `ShippingPostalCode`, `ShippingStateCode`, `ShippingStreet` | SUCCEEDED |
| 04:22:01.266 | SALESFORCE | INBOX_RECEIVED | Account CDC `UPDATE` | RECEIVED |
| 04:22:01.289 | HUB | INBOX_PROCESSED | echo of the hub's own write: `shipping_address` | ECHO |

SOQL on the Account at 04:22:50 UTC:
- Address: "8 Demo Warehouse Road, Pune, MH 411019, IN".
- `SB_Sync_Status__c` SYNCED; `SB_Last_Synced_At__c` 04:21:58.
- Last modified by the SyncBridge integration user.

## Results

- **Salesforce → ERP:** 1.7 s from CDC receipt to the ERP's event (04:01:34.938 → 04:01:36.683), about 5 s from the Salesforce commit.
- **ERP → Salesforce:** 1.1 s from the ERP event to the Salesforce write (04:21:58.629 → 04:21:59.685).
- **Echoes:** each direction's echo was recognised and not sent back.
- **FC-45 live:**
  - The ERP address write set the Account's `SB_Sync_Status__c` and `SB_Last_Synced_At__c`.
  - Earlier the same day, the operator marked SO-000123 DELIVERED. The Opportunity then showed `SB_ERP_Order_Status__c` DELIVERED with `SB_Last_Synced_At__c` 03:37:24 UTC.
- **FC-47, FC-48, FC-49:** fixed and confirmed live, as described above.
- **Not covered:** a conflict (both sides changing the address at once) is a separate demo scenario.
