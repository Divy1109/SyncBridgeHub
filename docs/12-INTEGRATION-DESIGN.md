# 12 · Integration Design

**Status:** v0.1.1 · 14 Dec 2026
**Owner role:** Integration engineer · **Source of truth for:** external integrations (INT-xx), Salesforce org configuration and field mappings, the mock ERP HTTP contract (ERPAPI, ERPADM), queue and message contracts (QUE, MSG), the canonical model and transformers
**Related:** [07 §9](07-SYSTEM-ARCHITECTURE.md) · [11 ops-api](11-API-SPECIFICATION.md) · [13 workflows](13-BUSINESS-LOGIC-AND-WORKFLOWS.md) · ADR-0003, 0007, 0008, 0009, 0011

**Salesforce console access.** The separate SyncBridge_Console External Client App uses the authorization code flow with PKCE. GET `/services/apexrest/syncbridge/console/me` returns orgId, userId, username and the highest Monitor permission, or 403. See the [local guide](../console/LIVE.md) for callback and data scope.

## 1. Integration landscape

| ID | Integration | Direction | Protocol / format | Auth | Data | Volume (design point) | Contract | Ordering | Idempotency | Limits | Error handling and retries | Monitoring | Failure impact | Fallback |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| INT-01 | Salesforce Pub/Sub API | SF → hub | gRPC (HTTP/2, TLS) `api.pubsub.salesforce.com:7443`, Avro | OAuth access token + instance URL + org ID as gRPC metadata (ADR-0009) | CDC `AccountChangeEvent`, `OpportunityChangeEvent`; PE `SB_Order_Submitted__e` | ≤ 10,000 deliveries / 24 h (DE allocation) | Pub/Sub proto (pinned commit); Avro schemas by ID | Replay order per channel | Inbox `(source, event_id)` | 72 h retention; DE 10,000 deliveries/24 h; 5 CDC entities | Reconnect 1 s → 60 s exponential with jitter; invalid replay → gap procedure (§2.3) | Listener lag, reconnects, delivery count | Changes not received; risk to replay window | Backfill + reconciliation |
| INT-02 | Salesforce REST + Composite sObject Collections | hub → SF | HTTPS JSON | Bearer token | Upserts/updates (Account, Opportunity, Product2, PricebookEntry), SOQL queries, `/limits` | ~2,000 calls / 24 h *(estimate)* | REST API version pinned at S1 | Per record via write queue | External-ID upsert; coalesced requests | Share of org API allocation (ADR-0011); 200 records per Collections call | §2.6 error map; governor | Write age, failures, API usage | Salesforce data stale | Queue holds writes; reconciliation |
| INT-03 | Salesforce Bulk API 2.0 (query) | hub → SF | HTTPS CSV | Bearer token | Backfill and reconciliation reads > 2,000 records | Rare | Bulk 2.0 query jobs | n/a | Re-run is safe (reads) | Bulk job allocations (verify) | Poll with back-off 5 s → 60 s; job failure → run `FAILED` | Backfill run status | Slower recovery | REST pagination |
| INT-04 | Salesforce OAuth token endpoint | hub → SF | HTTPS form POST (JWT bearer grant) | Signed JWT (hub private key) | Access token | A few per day | OAuth 2.0 JWT bearer | n/a | n/a | Login rate limits | Retry 3× (1 s, 5 s, 30 s); then health `DOWN` for Salesforce | Token failures | All Salesforce calls stop | None; alarm |
| INT-05 | Salesforce → ops-api | SF → hub | HTTPS JSON via Named Credential | Salesforce-signed JWT (ADR-0010) | ops-api calls from the LWC | ≤ 1,000 / day | [11](11-API-SPECIFICATION.md) | n/a | `Idempotency-Key` | Apex callout limits (100 per transaction, 120 s max) | LWC shows problem detail; user retries | 4xx/5xx rate | Console unavailable; sync unaffected | Direct API use by the owner |
| INT-06 | ERP HTTP API (mock ERP) | hub → ERP | HTTPS/HTTP JSON on the private network | API key header `X-ERP-Api-Key` (SSM) | Customers, orders, reservations, reads for reconciliation | ~500 calls / day | §3 | Per aggregate via SQS group | `Idempotency-Key` = command ID | Chaos rules; 429 possible | Resilience4j stack (§3.3); SQS back-off; DLQ | Circuit state, latency, error rate | Orders wait in queue | Queue buffering 14 days |
| INT-07 | SQS commands queue (QUE-01/02) | hub → hub (erp role) | AWS SQS FIFO | IAM role | MSG-01–07 | ~1,500 / day | §4 | FIFO per group | Dedup ID + command ID | FIFO 300 TPS/queue (far above need) | Visibility back-off; `maxReceiveCount` 10 → DLQ | Depth, oldest age, DLQ depth | Commands delayed | Outbox keeps unpublished rows |
| INT-08 | SQS events queue (QUE-03/04) | ERP → hub | AWS SQS FIFO | IAM role (mock ERP uses its own role/credentials) | MSG-10–13 | ~2,000 / day | §4 | FIFO per group | Event ID in inbox | As above | As above | As above | ERP changes delayed | ERP outbox holds rows |
| INT-09 | Amazon SNS | hub/AWS → the owner | Email | IAM | Alarm notifications | Few | CloudWatch alarm format | n/a | n/a | — | AWS-managed | — | Alerts missed | Dashboard |
| INT-10 | Amazon CloudWatch | hub → AWS | HTTPS (Micrometer, `awslogs`) | IAM role | Metrics (≤ 30), logs | 60 s step | [16](16-OBSERVABILITY-AND-OPERATIONS.md) | n/a | n/a | API throttling | Micrometer buffers and drops on failure (never blocks business threads) | Publish errors in logs | Blind spots | Local logs on host |
| INT-11 | AWS SSM Parameter Store | hub → AWS | HTTPS | IAM role | Secrets and configuration at startup | Startup only | ADR-0017 | n/a | n/a | API throttling | Fail fast at startup | Startup failure | Process does not start | None (by design) |
| INT-12 | Let's Encrypt (ACME via Caddy) | Caddy → LE | HTTPS ACME HTTP-01 | Account key | TLS certificate | Every ~60 days | ACME | n/a | n/a | LE rate limits | Caddy retries; staging CA for tests | Certificate expiry alarm (days left) | ops-api unreachable for Salesforce | Manual certificate |

## 2. Salesforce integration

### 2.1 Org configuration (Salesforce package CMP-13 and manual Setup steps)

| Item | Name / setting | Notes |
|---|---|---|
| Integration user | `syncbridge.integration@…`, profile *Minimum Access – API Only Integrations* (or the org's equivalent) | Licence availability in DE to verify ([22](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md)) |
| Permission set | `SyncBridge_Integration` | Read on Account, Opportunity, OpportunityLineItem, Product2, PricebookEntry; Edit on the `SB_*` fields, Account shipping fields, Product2 (Name, ProductCode, IsActive, `SB_ERP_Product_Id__c`), PricebookEntry (UnitPrice, IsActive); "API Enabled"; CDC/PE subscribe permissions. As deployed 17 Dec 2026: licence `SalesforceAPIIntegrationPsl`, which refuses an explicit `ApiEnabled` (API access comes from the API-only profile); shipping field permission is the compound `Account.ShippingAddress`; View All on Account and Opportunity for CDC; read on `Opportunity.Amount` and `Opportunity.AccountId`, which the snapshot and missed-order queries read (FC-54, 20 Dec 2026) |
| External Client App | `SyncBridge Hub` | JWT bearer, certificate, scopes `api` and `refresh_token, offline_access` (ADR-0009 amendment), pre-authorised for the profile *Minimum Access – API Only Integrations* |
| CDC selection | Account, Opportunity | 2 of 5 Developer Edition entity slots |
| Platform event | `SB_Order_Submitted__e`, publish behaviour **Publish After Commit** | Fields in §4.4 |
| Custom Metadata | `SB_Integration_Setting__mdt` record `Default`: `Order_Events_Enabled__c` (checkbox, default true) | Kill switch |
| Custom fields | Account: `SB_ERP_Customer_Id__c` (Text 20, External ID, Unique), `SB_Sync_Status__c`, `SB_Last_Synced_At__c`, `SB_Correlation_Id__c`. Opportunity: `SB_ERP_Order_Id__c` (Text 20, External ID, Unique), `SB_ERP_Order_Status__c` (picklist), `SB_Sync_Status__c` (picklist PENDING/SYNCED/FAILED/NEEDS_ATTENTION), `SB_Sync_Message__c` (Text 255), `SB_Correlation_Id__c` (Text 36), `SB_Last_Synced_At__c` (DateTime). Product2: `SB_ERP_Product_Id__c` (Text 20, External ID, Unique). PricebookEntry: `SB_ERP_Price_Key__c` (External ID — support on PricebookEntry to verify) | |
| Apex | `OpportunityTrigger`, `OpportunityTriggerHandler`, `OrderSubmissionPublisher`, `SyncMonitorController` + tests | ADR-0008 |
| LWC | `syncMonitor`, `syncRecordStatus` | |
| Custom permissions / permission sets | `SyncBridge_Viewer`, `SyncBridge_Operator`, `SyncBridge_Admin`; permission sets `SyncBridge_Monitor_Viewer/_Operator/_Admin` (each grants the custom permission and access to the matching External Credential principal) | ADR-0010 |
| Named / External Credential | `SyncBridge_OpsApi` / `SyncBridge_OpsApi_Cred` (JWT, RS256, 120 s; common claims `iss`, `aud` and a `sub` formula over the custom permissions; principals `sb_admin`/`sb_operator`/`sb_viewer`), certificate `SyncBridge_OpsApi_Signing` (created in the org, private key not exportable). The repository copies hold placeholders for the org ID and the ops-api URL | ADR-0010 |
| Remote site / CSP | Not needed with Named Credentials | |

### 2.2 Pub/Sub API subscription design
- One bidirectional `Subscribe` stream per channel, opened only by the listener leader (lease `listener`).
- Flow control: request `num_requested = 100`; request the next batch only after TX-01 (inbox + checkpoint) commits.
- Start position: stored replay ID (`ReplayPreset.CUSTOM`); if none exists (first start), `LATEST` and an initial backfill for the configured start date.
- **Idle channels:** keep-alive `FetchResponse`s carry `latest_replay_id`; the listener stores it in the checkpoint (no inbox rows), so an idle channel's checkpoint stays inside the retention window.
- Avro decoding: `GetSchema` once per schema ID (Caffeine, no expiry). Unknown schema versions are decoded generically and validated by the pipeline.
- Reconnect on stream error or `UNAVAILABLE`: exponential back-off 1 s → 60 s with full jitter; after 10 consecutive failures the channel state becomes `RECONNECTING` with an alarm.
- Token expiry (`UNAUTHENTICATED`): re-mint once, then reconnect.

### 2.3 Change event handling rules
| Situation | Rule |
|---|---|
| One CDC event lists several `recordIds` | Explode into one inbox row per record (`event_id = <uuid>:<recordId>`) with the same payload |
| `changeType` CREATE/UPDATE | Normal processing; `changedFields`/`nulledFields` tell which fields to consider |
| Header field lists are bitmaps (Pub/Sub API) | `changedFields`, `diffFields` and `nulledFields` arrive as bitmaps over the schema's field positions (`"0xC00000"`; `"5-0x09"` for the parts of the compound field at position 5). The Pub/Sub adapter decodes them to names (`LastModifiedDate`, `ShippingAddress.Street`) before the inbox stores the event; a bit with no field in the schema quarantines the event (FC-47) |
| State codes in CDC | CDC sends `StateCode` with the country (`IN_MH`) while SOQL and the order snapshot send `MH`; the Account CDC transformer drops a leading `<CountryCode>_` (FC-49) |
| State and country in SOQL | The org has state and country picklists, so `ShippingState`/`ShippingCountry` hold names ("Maharashtra", "India"); every hub read, reconciliation included, selects `ShippingStateCode`/`ShippingCountryCode` (FC-51) |
| Compound field in an UPDATE | Carries only the changed parts; the others are null. The Account handler completes the shipping address from the Salesforce side the hub last recorded (or the agreed base while Salesforce holds it); with no earlier value the address is not applied and the outcome note asks for a resync (API-07) (FC-47) |
| DELETE | `sync_record.status → SF_DELETED`; no delete in the ERP (BR-09) |
| UNDELETE | Treated as a snapshot refresh (fetch the record) |
| `GAP_*` events | Status `NEEDS_FETCH`, blocking the record's key: the ingest gap fetcher (reconciler role) reads the record by ID through the LIVE lane, stores it as an `SF_BACKFILL` snapshot (`DELETE` when not found) and closes the gap row `SKIPPED` in the same transaction |
| `GAP_OVERFLOW` | Stored `NEEDS_FETCH` with entity ID `*`; the gap fetcher opens a backfill for the entity over `[commitTimestamp − 5 min, now]` (trigger `GAP_EVENT`) and closes the row |
| Replay ID rejected on resubscribe (expired or invalid) | Gap procedure FR-04: backfill from `last_event_commit_ts − 5 min`, resubscribe from `LATEST` |
| `commitUser` = integration user **and** values equal what the hub last wrote | `ECHO` (FR-05). If the integration user changed values the hub did not send (another tool), process normally |
| `changeOrigin` contains `client=SyncBridge` | Supporting evidence for echo; never sufficient alone |

### 2.4 Field mappings

**Account ↔ ERP customer (ERP-01)**
| Salesforce | Canonical | ERP | Group / policy | Direction |
|---|---|---|---|---|
| `Account.Id` | `customer.sfAccountId` | `customer.external_ref` | key | SF → ERP |
| `Account.Name` | `customer.name` | `customer.name` | `name` · SOURCE_OF_TRUTH SF | SF → ERP |
| `ShippingStreet` | `address.street` | `shipping_street` | `shipping_address` · LWW 2 s | both |
| `ShippingCity` | `address.city` | `shipping_city` | same | both |
| `ShippingState` / `ShippingStateCode` | `address.state` | `shipping_state` | same | both |
| `ShippingPostalCode` | `address.postalCode` | `shipping_postal_code` | same | both |
| `ShippingCountry` / `ShippingCountryCode` | `address.country` (ISO alpha-2) | `shipping_country` | same | both |
| `SB_ERP_Customer_Id__c` | `customer.erpId` | `customer.id` | key | ERP → SF (after S1) |

State and country picklists: if enabled in the org, the `*Code` fields are used (assumption, [22](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md)).

**Opportunity + lines → ERP sales order (ERP-05/06)** — from the platform-event snapshot, never from separate queries
| Snapshot field | Canonical (`CanonicalOrder`) | ERP | Rule |
|---|---|---|---|
| `opportunity.id` | `externalRef` | `sales_order.external_ref` | unique |
| `opportunity.currencyIsoCode` (or org currency) | `currency` | `currency` | ISO 4217 |
| `account.id` → ERP customer ID from S1 | `customerId` | `customer_id` | S1 result |
| `account.shipping*` | `shippingAddress` | address snapshot columns | as of the win |
| `lines[].productCode` | `lines[].sku` | `order_line.sku` | |
| `lines[].erpProductId` (`Product2.SB_ERP_Product_Id__c`) | `lines[].productId` | `order_line.product_id` | missing → BR-02 validation failure |
| `lines[].quantity` | `lines[].quantity` | `quantity` | whole number ≥ 1 |
| `lines[].unitPriceMinor` | `lines[].unitPriceMinor` | `unit_price_minor` | Apex converts with the currency's decimal places; fractional remainder → validation failure |
| — | `lines[].lineTotalMinor` = qty × unit | `line_total_minor` | integer arithmetic (BR-03) |

**ERP → Salesforce**
| ERP source | Salesforce target | Write |
|---|---|---|
| `sales_order.id` | `Opportunity.SB_ERP_Order_Id__c` | S5 WRITE_BACK |
| `sales_order.status` | `Opportunity.SB_ERP_Order_Status__c` and `SB_Last_Synced_At__c` (FC-45; also on a reconciliation repair of the status) | On `SalesOrderStatusChanged` (forward-only rank, BR-10; an older version or a backward status is `STALE`, sync record `opportunity` keyed by the SO ID) |
| saga outcome | `SB_Sync_Status__c`, `SB_Sync_Message__c`, `SB_Last_Synced_At__c`, `SB_Correlation_Id__c` | S5 / C0 |
| `product.{sku,name,active}` | `Product2.{ProductCode, Name, IsActive}` upsert by `SB_ERP_Product_Id__c` | On `ProductUpserted` |
| `price.list_price_minor`, `currency` | Standard `PricebookEntry.UnitPrice` (minor units ÷ 10^digits as an exact decimal), `IsActive`; until Salesforce confirms the entry also `Product2` by `SB_ERP_Product_Id__c`, `Pricebook2Id` (`syncbridge.sync.standard-pricebook-id`) and, in a multi-currency org, `CurrencyIsoCode` | On `PriceChanged`; upsert by `SB_ERP_Price_Key__c` if supported, else query by (`Product2Id`, standard `Pricebook2Id`, `CurrencyIsoCode`) and update by ID (one extra REPAIR-lane call, cached) |
| `customer.id` | `Account.SB_ERP_Customer_Id__c`, `SB_Sync_Status__c` = SYNCED, `SB_Last_Synced_At__c` (FC-45) | S1 ENSURE_CUSTOMER success |
| `customer.shipping_*` | `Account.Shipping*`, `SB_Sync_Status__c` = SYNCED, `SB_Last_Synced_At__c` (FC-45) | On `CustomerAddressChanged`, through conflict rules |

### 2.5 Echo suppression and loop prevention
1. Every hub write sends `Sforce-Call-Options: client=SyncBridge`. The console BFF sends `client=SBConsole`, which the echo rules do not match (C06 §2).
2. After a successful write, the hub stores the hash of the values it wrote in `sync_record.group_state.<group>.sf.hash`.
3. An incoming CDC event whose `commitUser` is the integration user and whose group hashes equal the stored hashes is `ECHO` and ends there.
4. ERP side: commands carry `origin = SYNCBRIDGE`; the mock ERP copies it into resulting events (`causedBy.commandId`); the hub treats an ERP event caused by its own command with matching values as `ECHO`.

### 2.6 Salesforce write protocol and error map
- Updates by ID: `PATCH /services/data/vXX.X/composite/sobjects` with up to 200 records (`allOrNone: false`). Upserts by external ID: `PATCH /composite/sobjects/{sObject}/{externalIdField}`. Each call costs 1 API call (governor cost 1).
- One batch contains one sObject type and at most one request per record (guaranteed by coalescing).

| Salesforce result | Class | Action |
|---|---|---|
| success (per record) | — | `SUCCEEDED`; origins notified |
| `UNABLE_TO_LOCK_ROW` | Retryable | Back-off 5 s → 5 min, max 8 attempts |
| `REQUEST_LIMIT_EXCEEDED` (HTTP 403) | Retryable + governor `LIMIT_PAUSED` 15 min | Whole batch back to `PENDING` |
| HTTP 401 `INVALID_SESSION_ID` | Retryable once | Re-mint token, resend once |
| HTTP 5xx, timeout, connection reset | Retryable | Back-off; batch outcome unknown → resend is safe (upserts/updates are idempotent by value) |
| `FIELD_CUSTOM_VALIDATION_EXCEPTION`, `REQUIRED_FIELD_MISSING`, `INVALID_FIELD`, `MALFORMED_ID`, `INVALID_OR_NULL_FOR_RESTRICTED_PICKLIST`, `ENTITY_IS_DELETED`, `INSUFFICIENT_ACCESS_ON_CROSS_REFERENCE_ENTITY` | Permanent (record) | `FAILED`; origins notified (saga → `NEEDS_ATTENTION`); alarm |
| `DUPLICATE_VALUE` on upsert | Retryable once, then permanent | Race between two upserts for one external ID |

### 2.7 Queries
- SOQL via REST `query` with `queryMore` pagination; every page is one governed call.
- Backfill above 2,000 records and full reconciliation snapshots use Bulk API 2.0 query jobs (CSV), lane `BACKFILL` or `REPAIR`.
- The reconciler reads only fields needed for hashes, with `WHERE SystemModstamp >= :since` for incremental runs.

## 3. ERP integration (mock ERP contract)

### 3.1 Contract rules
- Base URL `http://mock-erp:8090/erp/v1` (Compose/VPC internal; not published to the internet). Admin endpoints `/erp/admin/*` are reachable only through SSM port forwarding in AWS.
- Header `X-ERP-Api-Key` required on every call (SSM `/syncbridge/demo/erp/api-key`); `X-Correlation-Id` propagated.
- `Idempotency-Key` (hub `commandId`) **required on every mutating call**; the ERP stores the first response for 30 days (ERP-08) and returns it for repeats; same key with a different body → `422 idempotency-key-reused`.
- Optimistic concurrency on customer address: `If-Match: "<version>"`; mismatch → `412 version-mismatch` with the current resource.
- Errors: RFC 9457 `application/problem+json`, `type = urn:mockerp:problem:<code>`.
- Time limits applied by the hub: connect 2 s, read 5 s.

### 3.2 Endpoints

| ID | Method and path | Request | Success | Errors | Used by |
|---|---|---|---|---|---|
| ERPAPI-01 | `PUT /customers/by-external-ref/{sfAccountId}` | `{ name, shippingAddress }` + `Idempotency-Key` | `200` existing / `201` created: `{ id: "C-000045", externalRef, name, shippingAddress, version }` | `400`, `422` | MSG-01 (S1) |
| ERPAPI-02 | `GET /customers/{id}` | — | `200` customer | `404` | resync, conflict re-read |
| ERPAPI-03 | `PUT /customers/{id}/shipping-address` | address + `If-Match` + `Idempotency-Key` | `200` `{ …, version: n+1 }`; emits `CustomerAddressChanged` | `412 version-mismatch`, `404`, `400` | MSG-07 |
| ERPAPI-04 | `POST /orders` | `{ externalRef, customerId, currency, shippingAddress, lines: [{ lineNo, productId, sku, quantity, unitPriceMinor }] }` + `Idempotency-Key` | `201` `{ id: "SO-000123", status: "CREATED", totalMinor: 13220000, version: 1 }` | `409 order-exists` (same `externalRef`, returns existing `orderId` and a `matches` flag), `422 unknown-product`, `422 unknown-customer`, `400` | MSG-02 (S2) |
| ERPAPI-05 | `GET /orders/{id}` | — | `200` order with lines and reservation | `404` | recon, resync |
| ERPAPI-06 | `GET /orders?externalRef={oppId}` | — | `200` `{ items: [order] }` (0 or 1) | — | S2 recovery, recon |
| ERPAPI-07 | `POST /orders/{id}/reservations` | `{}` + `Idempotency-Key` | `201` `{ reservationId: "R-000077", status: "HELD", lines: [...] }` | `409 out-of-stock` `{ shortages: [{ sku, requested, available }] }`, `409 invalid-state` | MSG-03 (S3) |
| ERPAPI-08 | `POST /orders/{id}/confirmation` | `{}` + `Idempotency-Key` | `200` `{ status: "CONFIRMED", version }`; emits `SalesOrderStatusChanged` | `409 invalid-state` (no HELD reservation or cancelled) | MSG-04 (S4) |
| ERPAPI-09 | `POST /orders/{id}/cancellation` | `{ reason }` + `Idempotency-Key` | `200` `{ status: "CANCELLED" }` (also when already cancelled) | `409 invalid-state` (confirmed or later) | MSG-06 (C2) |
| ERPAPI-10 | `POST /reservations/{id}/release` | `{}` + `Idempotency-Key` | `200` `{ status: "RELEASED" }` (also when already released) | `404`, `409 invalid-state` (consumed) | MSG-05 (C3) |
| ERPAPI-11 | `GET /products?modifiedSince=&cursor=&limit=` | — | `200` `{ items, nextCursor }` (≤ 200) | `400` | recon |
| ERPAPI-12 | `GET /prices?modifiedSince=&cursor=&limit=` | — | same | `400` | recon |
| ERPAPI-13 | `GET /customers?modifiedSince=&cursor=&limit=` | — | same | `400` | recon |
| ERPAPI-14 | `GET /orders?modifiedSince=&cursor=&limit=` | — | same | `400` | recon (each order with its reservation `{ id, status }`) |
| ERPAPI-15 | `GET /products/{id}` | — | `200` product | `404` | recon post-repair re-read (FR-45) |
| ERPAPI-16 | `GET /prices/{productId}:{currency}` | — | `200` price | `404` | recon post-repair re-read (FR-45) |
| ERPADM-01 | `POST /admin/faults` | `{ endpointPattern, httpMethod, faultType, probability, delayMs, remainingCount, ttlSeconds, seed }` | `201` rule | `400` | chaos demo/tests |
| ERPADM-02 | `GET /admin/faults` | — | `200` rules | — | |
| ERPADM-03 | `DELETE /admin/faults` | — | `204` (all rules removed) | — | |
| ERPADM-04 | `POST /admin/orders/{id}/fulfilment` | `{ status: "PICKING" \| "SHIPPED" \| "DELIVERED" }` | `200`; emits `SalesOrderStatusChanged` | `409 invalid-state` | demo UC-05 |
| ERPADM-05 | `PATCH /admin/customers/{id}` | `{ shippingAddress }` | `200`; emits `CustomerAddressChanged` | `404` | demo UC-08/09 |
| ERPADM-06 | `POST /admin/events/{id}/redeliver` | `{ copies: 1–5, outOfOrder: bool }` | `202`; queues the copies at the tail of the event's group, each with its own SQS deduplication ID | `404`; `409 invalid-state` when `outOfOrder` and no newer event of the group exists | duplicate/out-of-order tests UC-16 |
| ERPADM-07 | `PUT /admin/stock/{productId}` | `{ onHand: int ≥ 0 }` | `200`; no event (stock is not synced to Salesforce) | `404`; `409 invalid-state` if below `reserved` | demo UC-02 (lower `SKU-PUMP-100` to 6) |
| ERPADM-09 | `PATCH /admin/products/{id}` | `{ name?, active? }` | `200`; version + 1; emits `ProductUpserted` | `404` | demo UC-06 |
| ERPADM-10 | `PUT /admin/prices/{productId}:{currency}` | `{ listPriceMinor: int ≥ 0 }` | `200`; version + 1; emits `PriceChanged` | `404`, `400` | demo UC-06 |
| ERPADM-11 | `GET /admin/stock` | none | Product ID, SKU, on hand, reserved and updatedAt in items | — | CT-1.5 |
| ERPADM-12 | `GET /admin/events?limit=` | 1–100, default 50 | Original event metadata, newest first, no payload | 400 | CT-1.5 |
| ERPADM-13 | `DELETE /admin/faults/{id}` | UUID | 204 even if absent, leaves other rules intact | 400 | CTS-055 |
| ERPADM-08 | `PATCH /admin/silent/{entity}/{id}` | `{ field, value }` for `customer.shippingAddress`, `order.status`, `price.unitPriceMinor` (price `{id}` = `<productId>:<currency>`) | `200`; row `version` increases, **no event** and no outbox row (a change made outside any integration) | `404`, `400` | reconciliation drift tests FC-35, TS-012; demo step 10 |

**Fault types** (ERP-10, set through ERPADM-01): `HTTP_500`, `HTTP_503`, `HTTP_429` return that status without doing the work; `TIMEOUT` holds the connection past the hub's time limit without doing the work; `DELAY` adds `delayMs` and then does the work; `DUPLICATE_EVENT` and `OUT_OF_ORDER_EVENT` act on the ERP's outgoing events; `COMMIT_THEN_DROP` **does the work and commits it, including the idempotency record, then closes the connection without a response**, so the hub sees a timeout for work that succeeded (FR-41, FC-33). The hub must retry with the same `Idempotency-Key` and receive the stored response.

Example — ERPAPI-04 request (worked example):
```json
{
  "externalRef": "006J000000NwTrAIAV",
  "customerId": "C-000045",
  "currency": "INR",
  "shippingAddress": { "street": "14 Harbour Road", "city": "Pune", "state": "MH", "postalCode": "411001", "country": "IN" },
  "lines": [
    { "lineNo": 1, "productId": "P-000101", "sku": "SKU-PUMP-100", "quantity": 10, "unitPriceMinor": 1250000 },
    { "lineNo": 2, "productId": "P-000102", "sku": "SKU-VALVE-020", "quantity": 4, "unitPriceMinor": 180000 }
  ]
}
```
Response `201`: `{ "id": "SO-000123", "externalRef": "006J000000NwTrAIAV", "status": "CREATED", "totalMinor": 13220000, "currency": "INR", "version": 1 }`.

### 3.3 Resilience around the ERP (erp adapter, CMP-06)
Decorator order (outermost first): **bulkhead (10 concurrent) → circuit breaker → retry (2, idempotent calls only, 100 ms then 400 ms with jitter) → time limiter (connect 2 s, read 5 s) → HTTP call**.

| Setting | Value | Reason |
|---|---|---|
| Circuit breaker window | Count-based, 20 calls, minimum 10 | Small demo volume |
| Failure rate threshold | 50% | brief-style default |
| Slow-call threshold | 50% of calls slower than 3 s | Detect brown-outs |
| Open duration | 30 s, then 3 half-open trial calls | |
| Counted as failure | Timeouts, connection errors, 5xx, 429 | Not 4xx business errors (409 out-of-stock is a valid answer) |
| Breaker OPEN | ERP consumers stop polling SQS (listener container paused); messages stay in the queue; system audit event `ERP_CIRCUIT_STATE_CHANGED` | Avoid burning receive counts during an outage |
| Outer retry | SQS visibility back-off 30 s, 2 min, 10 min, 30 min, 30 min…; DLQ after 10 receives | ≈ 3.5 h before DLQ |
| Permanent errors (400, 404, 412 handled separately, 422) | Consumer records the failure and sends the message to the DLQ immediately (`SendMessage` to the DLQ, then delete), so a poison command does not block its group for hours | |

### 3.4 Command → outcome mapping (for the saga and sync modules)
| Command | ERP call | Outcome for `CommandOutcomeListener` |
|---|---|---|
| MSG-01 EnsureCustomer | ERPAPI-01 | `SUCCEEDED {customerId, externalRef, version, shippingAddress}` / permanent failure; the sync module observes success to link the Account and seed the address base |
| MSG-02 CreateSalesOrder | ERPAPI-04 | `SUCCEEDED {orderId}`; `409 order-exists` with `matches = true` → `SUCCEEDED`; `matches = false` → permanent failure `ORDER_MISMATCH` (alarm) |
| MSG-03 ReserveStock | ERPAPI-07 | `SUCCEEDED {reservationId}` / `BUSINESS_REJECTED OUT_OF_STOCK` (→ compensation) |
| MSG-04 ConfirmSalesOrder | ERPAPI-08 | `SUCCEEDED` (pivot) / permanent |
| MSG-05 ReleaseReservation | ERPAPI-10 | `SUCCEEDED` |
| MSG-06 CancelSalesOrder | ERPAPI-09 | `SUCCEEDED` |
| MSG-07 UpsertCustomerAddress | ERPAPI-03 | `SUCCEEDED {version}` / `VERSION_MISMATCH` → sync module runs conflict detection on the current customer carried in the 412 body (the re-read, with no ERP call inside TX-05) and resends with the current version if the hub's value still stands. One MSG-07 is in flight per Account; a newer value waits until its outcome |

## 4. Queue and message contracts

### 4.1 Queues
See [ADR-0003](adr/0003-sqs-fifo-messaging.md) for QUE-01–QUE-04 settings. Message attributes on every SQS message: `type`, `schemaVersion`, `correlationId`, `commandId` or `eventId`.

### 4.2 Envelope (JSON body)
```json
{
  "messageId": "0193b8e2-7d11-7000-8000-0000000000c2",
  "commandId": "0193b8e2-7d11-7000-8000-0000000000c2",
  "type": "CreateSalesOrder",
  "schemaVersion": 1,
  "occurredAt": "2026-12-12T09:41:05.920Z",
  "correlationId": "0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80",
  "causationRef": "saga:0193b8e2-7d02-7b3c-8d11-5a6b7c8d9e01:CREATE_ORDER:1",
  "replayOf": null,
  "aggregate": { "type": "order", "id": "006J000000NwTrAIAV" },
  "payload": { "...": "type-specific, see 4.3" }
}
```
Rules: consumers ignore unknown fields; `schemaVersion` increments on breaking change and consumers accept the current and previous version for one release; body ≤ 64 KB.

### 4.3 Message catalogue
| ID | Type | Queue / group | Producer → consumer | Payload (key fields) |
|---|---|---|---|---|
| MSG-01 | `EnsureCustomer` | QUE-01 · `order:<oppId>` | saga → erp adapter | `sfAccountId, name, shippingAddress` |
| MSG-02 | `CreateSalesOrder` | QUE-01 · `order:<oppId>` | saga → erp adapter | canonical order (§3.2 example) |
| MSG-03 | `ReserveStock` | QUE-01 · `order:<oppId>` | saga → erp adapter | `erpOrderId` |
| MSG-04 | `ConfirmSalesOrder` | QUE-01 · `order:<oppId>` | saga → erp adapter | `erpOrderId, reservationId` |
| MSG-05 | `ReleaseReservation` | QUE-01 · `order:<oppId>` | saga → erp adapter | `reservationId` |
| MSG-06 | `CancelSalesOrder` | QUE-01 · `order:<oppId>` | saga → erp adapter | `erpOrderId, reason` |
| MSG-07 | `UpsertCustomerAddress` | QUE-01 · `customer:<accountId>` | sync → erp adapter | `erpCustomerId, address, expectedVersion` |
| MSG-10 | `SalesOrderStatusChanged` | QUE-03 · `sales-order:<SO-id>` | mock ERP → hub inbox | `orderId, externalRef, status, version, occurredAt, causedBy` |
| MSG-11 | `CustomerAddressChanged` | QUE-03 · `customer:<C-id>` | mock ERP → hub inbox | `customerId, externalRef, address, version, occurredAt, causedBy` |
| MSG-12 | `ProductUpserted` | QUE-03 · `product:<P-id>` | mock ERP → hub inbox | `productId, sku, name, active, version` |
| MSG-13 | `PriceChanged` | QUE-03 · `price:<P-id>:<cur>` | mock ERP → hub inbox | `productId, currency, listPriceMinor, version` |
| MSG-20 | `AccountChangeEvent` (CDC) | Pub/Sub `/data/AccountChangeEvent` | Salesforce → listener | `ChangeEventHeader` + Name, Shipping* fields, `SB_ERP_Customer_Id__c` |
| MSG-21 | `OpportunityChangeEvent` (CDC) | Pub/Sub `/data/OpportunityChangeEvent` | Salesforce → listener | `ChangeEventHeader` + StageName, Amount, CloseDate, `SB_*` |
| MSG-22 | `SB_Order_Submitted__e` | Pub/Sub `/event/SB_Order_Submitted__e` | Apex → listener | §4.4 |

### 4.4 `SB_Order_Submitted__e` definition and snapshot schema (v1)
| Field | Type | Content |
|---|---|---|
| `Opportunity_Id__c` | Text(18) | Opportunity ID |
| `Account_Id__c` | Text(18) | Account ID |
| `Correlation_Id__c` | Text(36) | UUID set in the before-update trigger |
| `Schema_Version__c` | Number(3,0) | `1` |
| `Snapshot_Json__c` | Long Text Area (131,072) | JSON below |

```json
{
  "opportunity": { "id": "006J000000NwTrAIAV", "name": "Northwind Traders - pump order", "closeDate": "2026-12-12", "currencyIsoCode": "INR", "amountMinor": 13220000 },
  "account": { "id": "001J000000NwTrAIAQ", "name": "Northwind Traders",
               "shippingAddress": { "street": "14 Harbour Road", "city": "Pune", "state": "MH", "postalCode": "411001", "country": "IN" } },
  "lines": [
    { "lineNo": 1, "productCode": "SKU-PUMP-100", "erpProductId": "P-000101", "quantity": 10, "unitPriceMinor": 1250000 },
    { "lineNo": 2, "productCode": "SKU-VALVE-020", "erpProductId": "P-000102", "quantity": 4, "unitPriceMinor": 180000 }
  ],
  "submittedBy": "005J0000004AbCdIAK",
  "submittedAt": "2026-12-12T09:41:04.812Z"
}
```
With state and country picklists on (the DE org has them), `state` and `country` are the ISO codes (`MH`, `IN`); otherwise the typed text. The currency is the Opportunity's `CurrencyIsoCode` in a multi-currency org, otherwise the org currency. The hub checks `amountMinor = Σ quantity × unitPriceMinor`; a mismatch (e.g. discounts) fails validation with a clear message in v1.

## 5. Canonical model and transformers

- Canonical types (module `sync.domain`): `CanonicalCustomer`, `CanonicalAddress`, `CanonicalOrder` (built with a Builder that validates BR-02/BR-03), `CanonicalProduct`, `CanonicalPrice`, `CanonicalOrderStatus`.
- `TransformerRegistry` (Registry/Factory, brief §2.7) maps `(source, entity, schemaVersion)` → transformer (`AccountCdcTransformer`, `OrderSubmittedTransformer`, `ErpCustomerEventTransformer`, …). Adding an entity = new transformers + field policies + mapping config (NFR-16).
- Validation pipeline (Chain of Responsibility): envelope → schema version → required fields → referential checks (product mapping) → business rules; first failure classifies the event (`PERMANENT` → quarantine after attempts, `RETRYABLE` → back-off).

## 6. Contract testing and versioning

| Contract | Test |
|---|---|
| ERP HTTP API | Consumer-side WireMock stubs generated from §3.2 examples and verified against the real mock ERP in an integration test (both directions) |
| Messages MSG-01–13 | JSON Schema per message type in `contracts/`; producers and consumers validated in tests |
| Pub/Sub | Recorded Avro events replayed through the gRPC fake; one manual run against the DE org per slice |
| Salesforce REST | WireMock stubs built from recorded DE responses (scrubbed) |
| ops-api | OpenAPI generated from code compared with [11](11-API-SPECIFICATION.md) |
