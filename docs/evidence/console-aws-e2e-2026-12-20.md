# Console end-to-end test on AWS · 20 Dec 2026

**Where:** `https://<name>.duckdns.org/console/`, demo mode, signed in as the presenter (admin). The AWS hub is the only writer, and failure controls are off. Hub and console run `9689ade`; the org has the FC-54 grant. Times are IST (UTC+5:30).

**How:** in a browser. Salesforce values were checked with `sf data query`.

## 1. Automated, local (`console/`)

| Command | Result |
|---|---|
| `npm run lint` (ESLint and dependency rules) | pass |
| `npm test` | 37 of 37 |
| `npm run build` | pass |
| `npm run e2e` (Playwright, fixtures) | 17 of 17, 29.6 s |

## 2. Every page, live

| App | Pages | Result |
|---|---|---|
| Hub | Operations, Transactions, Sagas, Queues, Inbox, Dead letters, Conflicts, Reconciliation, Flows, Governor, Experiments | all load with live data; BFF reads 200 in 45–151 ms |
| Mock ERP | Today, Orders (203), Inventory, Customers, Products, Prices, Reservations (202), Events | all load |
| Other | Playground, Scenarios, Settings | load |

## 3. Scenarios, live

| Scenario | Steps | Result |
|---|---|---|
| SCN-01 won deal → ERP order | Draft `006…inFZQAZ` (1 × SKU-PUMP-100 and 2 × SKU-VALVE-020, ₹16,400). Closed Won at 13:11:42 | SO-000326 created, reserved and confirmed by 13:11:44; Salesforce `SYNCED`; stock 1799 → 1798 and 1600 → 1598 ✓ |
| SCN-02 fulfilment | Picking, Shipped and Delivered from the Playground | Hub processed each status (13:12:10, 13:12:22, 13:12:36). Salesforce shows `DELIVERED` / `SYNCED`, the reservation `Consumed`, and each of the hub's own writes came back marked `ECHO` ✓ |
| SCN-03 out of stock | Draft `006…ioizQAB`, 10 × SKU-SEAL-005 with 6 on hand. Closed Won at 13:13:36 | Reserve failed `ERP_OUT_OF_STOCK` (requested 10, available 6) at 13:13:38; C2 cancelled SO-000327; saga `Compensated`; Salesforce `Failed` with the reason; stock unchanged at 6 ✓ |
| SCN-04 address, ERP → Salesforce | ERP street of C-000045 changed to "37 Quiet Lane", then back to "36 Quiet Lane" | Salesforce had each value within about 12 s (`SB_Sync_Status__c` `SYNCED`) ✓ |
| SCN-04 address, Salesforce → ERP | Playground **Edit address** | ✗ **Could not save.** The form held "Maharashtra" and "India" in its State code and Country code fields and refused them: "Please match the requested format". FC-55 below |

## 4. Findings

| # | Finding | Effect | Status |
|---|---|---|---|
| 1 | **FC-55.** The console on AWS ran without `SF_ADDRESS_CODES=true`. This org has state and country picklists, and the hub reads `ShippingStateCode` and `ShippingCountryCode` (FC-51), but the console read `ShippingState` and `ShippingCountry` | No Salesforce address edit possible from the Playground | Fixed in `compose.yaml`, with `ConsoleAddressCodesTest`. Needs a deploy run |
| 2 | 13 full page loads within a minute hit the BFF's limit of 10 stream opens per session per minute (429). The page showed "Updates disconnected · changes blocked" | Recovered by itself in under a minute; clicking links inside the app opens no new stream | By design (C06); recorded |
| 3 | After SCN-03 the Playground's ERP panel says "No linked order yet", and the picker says "No order". A failed write-back writes no `SB_ERP_Order_Id__c`, but the hub panel shows SO-000327 | The cancelled order is visible only in the hub panel and the ERP app | Open |
| 4 | The Playground timeline covers the saga's correlation only. Picking, Shipped and Delivered are separate correlations, seen on the Inbox page and the record history | Fulfilment is not on the Playground timeline | By design (C03 §2); recorded |
| 5 | In demo mode Settings says "Local Hub", and Scenarios offers "Explore local ERP controls" | Wording only | Open |
| 6 | The Operations "ERP circuit" tile reads "Unknown": the hub's status answer has `circuit: null` | Minor | Open |
| 7 | Event 2488 (the FC-54 resync) shows `Skipped` with code `SF_VALIDATION` kept from its failed attempts. The fetch at 13:06:33 produced snapshot 2489, skipped because nothing had changed | Correct outcome, but the stale code may mislead | Open |

**Not covered:** SCN-05 to SCN-12 (they need failure or global controls, which are off on AWS by design, or an exclusive writer); the guided runner, which runs only on fixtures; the Salesforce → ERP address edit until the fix is deployed.
