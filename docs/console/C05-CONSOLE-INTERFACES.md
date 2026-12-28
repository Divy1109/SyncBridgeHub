# C05 · Console Interfaces

**Status:** Proposed · v0.1.1 · 17 Dec 2026
**Owner role:** API designer · **Source of truth for:** the console API (CAPI), live stream events (CEVT), every upstream call the console makes, and the changes it needs in existing systems (CHG)
**Related:** [C04 architecture](C04-CONSOLE-ARCHITECTURE.md) · [C06 security](C06-CONSOLE-SECURITY.md) · [11 ops-api](../11-API-SPECIFICATION.md) · [12 §3 mock ERP contract](../12-INTEGRATION-DESIGN.md#3-erp-integration-mock-erp-contract) · [ADR-0022](../adr/0022-console-authentication.md) · [ADR-0023](../adr/0023-console-live-updates.md)

**Local implementation.** CHG-01–06 and CHG-10 approved for local use. The [running profile](../../console/LIVE.md) returns UI projections, keeps the Hub and ERP datasets separate from AWS, and blocks org writes. For the private permit contract see [11](../11-API-SPECIFICATION.md). This profile does not enable the full proposed inventory below. CHG-07 is built for the AWS demo (18 Dec 2026, [C09 §2](C09-CONSOLE-INFRASTRUCTURE-AND-OPERATIONS.md#2-aws-demo-stack)): there the AWS hub stays the only writer, the console may edit ERP stock and fulfil orders, and fault controls stay off; it awaits the owner's approval of the deploy.

## 1. Conventions

| Rule | Value |
|---|---|
| Base path | `/console/api/v1` (web app at `/console/`, auth at `/console/auth/`) |
| Format | JSON, UTF-8; times ISO-8601 UTC; money `{ amountMinor, currency }` |
| Auth | Session cookie `sbc_session` (`HttpOnly`, `Secure` in demo, `SameSite=Strict`, path `/console`) |
| CSRF | Every non-GET request carries `X-Console-CSRF` equal to the session's token (sent once in CAPI-01) and an `Origin` equal to `CONSOLE_PUBLIC_URL` |
| Correlation | `X-Correlation-Id` echoed; for hub calls the BFF forwards it, so console and hub logs join |
| Action identity | UUID `Idempotency-Key` per intent. Forward Hub keys on supported writes. Treat ERP administration and Salesforce composite operations as potentially non-repeatable. |
| Reasons | Hub recovery actions need `reason` (10–500 characters) as the ops-api does |
| Errors | RFC 9457 with safe code, source, permitted detail and correlation. Suppress confidential fields and upstream bodies. |
| Rate limits | Per session: 120 reads and 30 actions a minute *(proposed)*; `429` with `Retry-After` |

Console problem codes: `unauthenticated` 401, `forbidden` 403, `csrf-failed` 403, `not-found` 404, `validation-failed` 400, `mode-forbidden` 403 (lab in demo), `org-budget-exhausted` 429, `rate-limited` 429, `upstream-error` 502 (with the upstream problem), `upstream-unavailable` 503, `internal-error` 500.

Disable double submission. Coalesce in-flight requests by verified actor, operation and key, binding a canonical request hash. Reject changed bodies with 409. A bounded in-memory result cache is a convenience within the live session. It gives no protection across restarts. Hub receiver keys and ERP business-command deduplication apply only to their documented contracts. A Salesforce all-or-none composite is atomic within that request.

On an ambiguous mutation, stop automation, return “Outcome unknown”, inspect the relevant order, draft candidates, address/version, stock, matching rule or Hub action and require fresh review. Never resend unkeyed mutations automatically, including after reload or a lost session. Do not infer ownership from matching values. If proof is impossible, leave the operation unresolved. Stronger guarantees would need a receiver-enforced unique operation reference.

## 2. Session and identity

| ID | Method and path | Purpose | Response |
|---|---|---|---|
| CAPI-01 | `GET /console/api/v1/session` | Who am I, what may I do, which mode | `{ user: { id, username }, role, capabilities: [...], mode, lab, timing: {…}, csrfToken, versions: { console, hub, erp } }`; 401 without a session |
| CAPI-02 | `GET /console/auth/login?returnTo=` | Start OAuth (PKCE, `state`, `nonce`) | 302 to the org's authorize URL |
| CAPI-03 | `GET /console/auth/callback` | Code exchange, role lookup (CHG-06), session creation | 302 to `returnTo` (same-origin paths only) or SCR-01 with the refusal reason |
| CAPI-04 | `POST /console/auth/logout` | End session, revoke the org token | 204 |

A valid session response is independent of order and operations data. Versions and timings are optional, with source age or an unavailable reason. A degraded sibling cannot block navigation. C06 revalidation still applies.

## 3. Live stream

**CAPI-05** · `GET /console/api/v1/stream` opens one authorised SSE stream per interested tab. The initial snapshot carries an opaque stream handle, selection generation, source ages and a cursor. **CAPI-06** · `PUT /console/api/v1/stream/focus` takes `{ streamId, generation, correlationId }` or a sync record ID, or clears focus. Validate session, role, resource access and generation, then acknowledge a new generation and send a replacement snapshot for that stream alone. A stale handle cannot redirect another session. Never accept a stream handle as authorisation.

| ID | Event | Data | Emitted when |
|---|---|---|---|
| CEVT-01 | `status` | API-01 subset: backlogs, DLQ open, circuit, listener per channel, flows summary, governor summary, last reconciliation, timing settings | A field changed |
| CEVT-02 | `trace` | New or changed entries of the focused correlation (API-33 entry shape) | Entry appeared or changed status |
| CEVT-03 | `saga` | Saga ID, status, steps with status, attempt, command ID, times | Step change |
| CEVT-04 | `dlq` | Open DLQ messages (masked list) | List changed |
| CEVT-05 | `governor` | Lanes: tokens, state, floors; share | Changed |
| CEVT-06 | `flows` | Flow states with who and why | Changed |
| CEVT-07 | `conflicts` | Open conflict case IDs and summary (masked) | Changed |
| CEVT-08 | `recon` | Latest runs and diff counts | Changed |
| CEVT-09 | `sim` | Armed controls with TTL, external rules, expiries | Arm, disarm, expiry, external change |
| CEVT-10 | `health` | Per source: last success, age, error; budgets (observer reads/min, rolling org charges); `session-expired` | Any change; every 10 s as a heartbeat |
| CEVT-11 | `scenario` | Run ID, step, checkpoint state, observed values, message | Run progress |
| CEVT-12 | `erp` | Isolated mock ERP event head: count only | The latest 20 ERP events changed |

Each event has `id`, `source`, `fetchedAt`, generation and role-filtered `data`. Resume with `Last-Event-ID` only for the same session, authorisation epoch, stream and selection. Use a fresh snapshot and handle on gaps, epoch changes or eviction, discard old frames and clear client caches on logout. Send run progress only to its owner. Recorded proofs never enter the stream.

**Local implementation (17 Dec 2026, [observer](../../console/bff/src/observer.ts)).** Every connection first gets `ready` with its stream handle. A `Last-Event-ID` still inside the 500-frame ring replays the missed broadcast frames; otherwise `snapshot` follows with source ages and tells the tab to re-read everything. Focused `trace` frames go only to the stream that set the focus and are never replayed. CAPI-06 takes `{ streamId, correlationId }` (null clears it) from the owning session with CSRF and returns the new generation; focus by sync record ID and the authorisation epoch are not built. Frames carry counts, states and a fingerprint, never names, addresses or summaries, plus `invalidate`: the console views that changed. The tab re-reads those views through its own session, so role filtering stays on the REST path. CEVT-03 and 04 therefore carry a count and fingerprint, not the list. CEVT-09 and 11 are not emitted yet; the fixture service still sends a plain `changed` event.

## 4. Console API

Roles: V viewer, O operator, A admin. "Upstream" names the only call(s) each endpoint may make ([C06 §6](C06-CONSOLE-SECURITY.md#6-upstream-allow-lists)).

### 4.1 Salesforce panel

| ID | Method and path | Roles | Upstream | Org calls |
|---|---|---|---|---|
| CAPI-10 | `GET /salesforce/accounts?search=` | V O A | SOQL Accounts with `Shipping*Code`, `SB_Sync_Status__c`, `SB_ERP_Customer_Id__c`, `SB_Last_Synced_At__c` (≤ 50 rows) | 1 |
| CAPI-11 | `GET /salesforce/accounts/{id}` | V O A | SOQL one Account with its Opportunities | 1 |
| CAPI-12 | `PATCH /salesforce/accounts/{id}/shipping-address` `{ street, city, stateCode, postalCode, countryCode }` | O A | REST update Account as the user | 1 |
| CAPI-13 | `GET /salesforce/opportunities?accountId=` | V O A | SOQL with stage, amount, `SB_*` fields (≤ 50) | 1 |
| CAPI-14 | `POST /salesforce/opportunities` `{ accountId, lines: [{ pricebookEntryId, quantity }] }` | O A | Composite: Opportunity + line items, `allOrNone` | 1 |
| CAPI-15 | `POST /salesforce/opportunities/{id}/closed-won` | O A | REST update `StageName = Closed Won` | 1 |
| CAPI-16 | `GET /salesforce/products` | V O A | SOQL standard price book entries (cached 5 min per session) | 1 |
| CAPI-17 | `GET /salesforce/budget` | V O A | last confirmed CHG-10 allowance and timestamp, unknown if stale | 0 |

### 4.2 ERP panel

| ID | Method and path | Roles | Upstream |
|---|---|---|---|
| CAPI-20 | `GET /erp/customers` and `/erp/customers/{id}` | V O A | Customer export and ERPAPI-02 detail |
| CAPI-21 | `GET /erp/catalogue` | V O A | ERP product and price exports + stock (CHG-03) |
| CAPI-22 | `GET /erp/orders` and `/erp/orders/{id}` | V O A | Order export for summaries, ERPAPI-05 single order for lines and reservation |
| CAPI-23 | `POST /erp/orders/{id}/fulfilment` `{ status: SHIPPED \| DELIVERED \| PICKING }` | O A | ERPADM-04 |
| CAPI-24 | `PATCH /erp/customers/{id}/shipping-address` | O A | ERPADM-05 |
| CAPI-25 | `PUT /erp/stock/{productId}` `{ onHand }` | O A | ERPADM-07 |
| CAPI-26 | `PUT /erp/prices/{productId}:{currency}` `{ listPriceMinor }` | O A | ERPADM-10 |
| CAPI-27 | `PATCH /erp/products/{id}` `{ name?, active? }` | O A | ERPADM-09 |
| CAPI-28 | `GET /erp/events?limit=` | V O A | Recent ERP outgoing events (CHG-04) |

Export-backed lists respect upstream pagination and bounded result sizes. State loaded coverage. Only offer order links backed by a returned ID. The BFF masks viewer fields across ERP, org, Hub, errors, events and exports before delivery. Use approved demo records and permissions even for synthetic data.

### 4.3 Hub reads (on demand, as the user)

| ID | Method and path | Roles | Upstream |
|---|---|---|---|
| CAPI-30 | `GET /hub/status` | V O A | API-01 |
| CAPI-31 | `GET /hub/traces/{correlationId}` | V O A | API-33 permitted projection, no raw bypass |
| CAPI-32 | `GET /hub/focus?sfId=&erpId=&recordId=` | V O A | One validated lookup via API-05/06, then API-36. Return verified links, observed correlations with timestamps and truncation. Unlinked Opportunity may use API-11 by business key. |
| CAPI-33 | `GET /hub/sync-records/{id}/timeline?from=&to=&limit=` | V O A | API-36 |
| CAPI-34 | `GET /hub/sagas?businessKey=&correlationId=&status=&cursor=` and `/hub/sagas/{id}` | V O A | API-11, API-12 |
| CAPI-35 | `GET /hub/dlq` and `/hub/dlq/{id}` | V O A | API-15, API-16 |
| CAPI-36 | `GET /hub/conflicts` and `/hub/conflicts/{id}` | V O A | API-21, API-22 |
| CAPI-37 | `GET /hub/reconciliation-runs`, `/{id}`, `/{id}/diffs` | V O A | API-27, API-28, API-29 |
| CAPI-38 | `GET /hub/governor` | V O A | API-32 |
| CAPI-39 | `GET /hub/flows` and `/hub/inbox-events?…` | V O A | API-19, API-08 |

### 4.4 Hub recovery actions

Use a closed operation map, including scenario and reset paths. Always require an explicit confirmation bound to the selected target, action, validated arguments and displayed version. Require a trimmed reason of 10–500 characters on execution, a fresh key for each intent and a role check at commit. Refresh and re-review on 409. A preview is never an execution authorisation.

| Review type | Supported upstream calls | Before confirmation |
|---|---|---|
| Hub dry run | API-07, 09, 10, 13, 14, 17, 18, 23, 30 | Only these routes accept `?dryRun=true`. Show permitted returned effects and risk. Use a separate execution key. |
| Local confirmation | API-20 flow, 26 run, 31 dismissal, 35 share | Display intended change from read state. Reject preview flags at the BFF and send zero requests to the upstream write route until confirmed. |

Include `expectedVersion` from a fresh authorised read for API-13, 14, 20, 23 and 35. Show an unavailable action when the version is absent. Replay requires a valid eligible ERP command, preserving its original `command_id` independently of the new operator request key. Never replay unparsed bodies or ERP events.

| ID | Method and path | Roles | Upstream |
|---|---|---|---|
| CAPI-40 | `POST /hub/dlq/{id}/replay` | O A | API-17 |
| CAPI-41 | `POST /hub/dlq/{id}/discard` | A | API-18 |
| CAPI-42 | `PUT /hub/flows/{flowId}/state` `{ state, reason, expectedVersion }` | O A | API-20 |
| CAPI-43 | `POST /hub/conflicts/{id}/resolution` with choice, reason, expectedVersion | O A | API-23 |
| CAPI-44 | `POST /hub/reconciliation-runs` | O A | API-26 |
| CAPI-45 | `POST /hub/reconciliation-diffs/{id}/repair` and `/dismissal` | O A | API-30, API-31 |
| CAPI-46 | `POST /hub/sagas/{id}/retry` and `/compensation` with reason and expectedVersion | O A | API-13, API-14 |
| CAPI-47 | `POST /hub/sync-records/{id}/resync` | O A | API-07 |
| CAPI-48 | `POST /hub/inbox-events/{id}/retry` and `/skip` | O A | API-09, API-10 |
| CAPI-49 | `PUT /hub/governor/share` `{ sharePercent, reason, expectedVersion }` | A | API-35 |

### 4.5 Simulator

| ID | Method and path | Roles | Behaviour |
|---|---|---|---|
| CAPI-50 | `GET /sim/catalogue` | V O A | Controls with tier, availability for this mode and role (and why not), parameter schema, presets |
| CAPI-51 | `POST /sim/controls/{simId}` | O A (SIM-14 admin) | Validate scope, role, parameters, isolation, run ownership and cleanup. Temporary effects require TTL and return ID and original expiry. One-shot actions return outcome and verification reference. Reject concurrent mutations. |
| CAPI-52 | `DELETE /sim/controls/{armedId}` | O A | Owner and original capability required, single targeted removal only. Refuse unknown ownership, mismatch or global clear. |
| CAPI-53 | `GET /sim/active` | V O A | Armed controls and external faults |
| CAPI-54 | `POST /sim/reset` | O A | Preview required. Return scoped plan, expected versions, exclusions and expiring confirmation ID bound to owner and run. Apply only revalidated changes. Return per-item outcomes including unresolved items. |
| CAPI-55 | `POST /lab/toxics` with approved proxy, kind, latency and TTL | O A | Exclusive local lab with independent expiry only. Route absent in demo. |
| CAPI-56 | `DELETE /lab/toxics/{id}` | O A | As above |

### 4.6 Scenarios and proofs

| ID | Method and path | Roles | Behaviour |
|---|---|---|---|
| CAPI-60 | `GET /scenarios` | V O A | Catalogue with availability |
| CAPI-61 | `POST /scenarios/{scnId}/runs` | O A (SCN-12 admin) | Readiness and exclusive environment claim before mutation, 409 on conflict. Return run ID. |
| CAPI-62 | `GET /scenario-runs/{runId}` | O A | Owner only, steps and sanitised observations |
| CAPI-63 | `POST /scenario-runs/{runId}/advance` | O A | Owner only, confirm manual step with original capability |
| CAPI-64 | `DELETE /scenario-runs/{runId}` | O A | Stop own run, verify safe cleanup and list unresolved effects |
| CAPI-70 | `GET /proofs` | V O A | Recorded proofs (SIM-18–21) and approved supplemental evidence, each with slug, date, commit and test names |
| CAPI-71 | `GET /proofs/{proofSlug}` | V O A | One recorded timeline |
| CAPI-72 | `GET /scenario-runs/{runId}/summary.md` | O A | Owner only, sanitised CFR-37 export |

## 5. Upstream call inventory

| System | Calls | Identity | Budget |
|---|---|---|---|
| Hub ops-api | API-01, 05, 06, 08, 11, 12, 15, 16, 19, 21, 22, 27–29, 32, 33, 36 reads and §4.4 actions | Console JWT, observer `sb-viewer` or signed-in role with actor | Observer ≤55 reads/min, honour actual principal sharing, 60 reads and 20 mutations/min |
| Mock ERP | Exports, ERPAPI-02/05, ERPADM-01/02 and 04–10, CHG-03/04 | Server-held ERP key | Bound reads and edits by session |
| Salesforce org | OAuth protocol, role endpoint, SOQL, updates and composite | Signed-in user, verified org | CHG-10 before every data request, including role checks. Counts in §4.1 exclude revalidation and extra pages. |
| Toxiproxy | `/proxies`, `/proxies/{name}/toxics` | none (local network only) | — |

The console never calls the hub's database, SQS, or the hub's Salesforce integration user.

## 6. Changes to existing systems

These are proposals requiring approval before implementation. CHG-01 and CHG-10 affect trust and quota enforcement. The browser has no private API access. No proposal changes order rules, message ordering or compensation.

| ID | System | Change | Why | Contract impact | Tests | Documents |
|---|---|---|---|---|---|---|
| CHG-01 | Hub | Accept a second JWT issuer: `iss` `syncbridge-console`, `aud` `syncbridge-ops-api`, RS256 with a configured public key; same `sub` → role mapping, same claim rules, 2-minute expiry; off unless `syncbridge.ops-api.console-issuer.public-key-pem` is set; audit records the issuer | The BFF must call the ops-api without going through Apex ([ADR-0022](../adr/0022-console-authentication.md)) | Security control change; ops-api paths unchanged | New hub tests: valid console token per role, wrong key, wrong `aud`, expired, issuer disabled, audit issuer | 11 §2.3, 14 §3, ADR-0010 cross-reference, 17 (TS rows) |
| CHG-02 | Hub | API-01 gains an additive `settings` object: ERP command and event retry delays, reconciliation settle | The timing banner shows the real values (CFR-04) | Additive field ([11 §2.8](../11-API-SPECIFICATION.md#28-versioning)) | API-01 test asserts the block | 11 API-01 |
| CHG-03 | Mock ERP | `GET /erp/admin/stock` → `{ items: [{ productId, sku, onHand, reserved, updatedAt }] }` | No read of stock exists today | New admin read endpoint | Mock ERP IT | 12 §3.2 (new ERPADM ID) |
| CHG-04 | Mock ERP | Recent event metadata via `GET /erp/admin/events?limit=1..100` with ID, aggregate, type, version, publication state and times. Require targeted `DELETE /erp/admin/faults/{id}` before rule controls. | Inspect and redeliver by ID, disarm safely | Private admin additions, delete only the named rule | ERP IT, CTS-026, 055 | 12 §3.2 |
| CHG-05 | Salesforce | External Client App `SyncBridge_Console`, web server flow, PKCE, `openid api`, no refresh, exact registered callbacks | ID token and delegated access | Org metadata | CTS-050 and recorded org test | 12 §2, 14 §3 |
| CHG-06 | Salesforce | Apex REST `GET /services/apexrest/syncbridge/console/me` returning `{ userId, orgId, username, role }` from the custom permissions with the same precedence as ADR-0010's `sub` formula; test class | The BFF learns the user's role without SOQL on permission set internals | New Apex class | Apex tests ≥ 90 % of the class | 12, 14 |
| CHG-07 | Deploy | Compose service `console` (192 MB), Caddy route `/console/*` with streaming kept open for SSE, ECR repository, SSM parameters (issuer key, client secret, session secret), `deploy.yml` builds and pushes the third image, smoke check `GET /console/healthz` | Run on the demo stack | Infrastructure change: The owner approves the apply | `actionlint`, `tofu validate`, Caddy validate, ZAP baseline | 19 §2–§6, 16 smoke checks |
| CHG-08 | Local Compose | Profile `lab`: Toxiproxy with proxies `sqs`, `postgres`, `erp`; an override pointing the hub at the proxies and independent host-side teardown for temporary effects | Lab controls (CFR-28) | Local only | Compose config check; CTS-033 | 19 §11 |
| CHG-09 | CI | Job `console`: `npm ci`, lint, typecheck, dependency-cruiser, unit, build, Playwright against Compose; Trivy on the console image; Dependabot for npm | Same gates as the hub | CI change | The job itself | 19 §6, 17 §8 |
| CHG-10 | Hub governor | Private delegated permit and usage feedback for Salesforce data requests, with durable rolling console cap | Preserve ADR-0011 | Proposed internal contract and scoped quota storage, explicit review required | CTS-039, 051, 052 and ArchUnit | 07, 10, 11, 13, 14, 17, ADR-0022 |

**CHG-10 decision boundary.** Proposed server-to-server permit request carries a unique request ID, configured org, verified actor or login identity and operation enum. Bind to a separate console service audience with no operator powers. Never expose the port via Caddy. A Hub application service in the Salesforce module charges the existing governor and a per-org rolling console allowance before issuing a short-lived one-use decision. Deny on missing state or exhausted allocation. Keep minimal request-ID, time and charge records for the rolling window. No new access to other modules' tables.

The BFF dispatches once after commit, includes `Sforce-Call-Options: client=SBConsole` (never a value containing `client=SyncBridge`, which the hub reads as a sign of its own writes), then reports sanitised quota headers and limit outcomes by request ID. Duplicate feedback is harmless. A missing response never refunds or reissues permission. Count each page and retry separately. The governor owns lane assignment. Propose REPAIR for console traffic so delegated requests cannot reserve LIVE capacity. Test whether this leaves sufficient headroom to revalidate sessions. Bootstrap uses the verified OIDC subject before the role lookup. Deny service tokens with an ops audience and deny permit tokens at ops routes. No user token reaches Hub. Authentication protocol redirects, exchange and revocation are distinct from org data requests. Confirm lane policy, storage, issuer binding and failure behaviour at COQ-13 before build. No bypass if declined.

## 7. Example: arming SIM-06

```http
POST /console/api/v1/sim/controls/SIM-06
X-Console-CSRF: 3f0c…
Idempotency-Key: 0193c1a0-6b1e-7000-8000-00000000a106
Content-Type: application/json

{ "params": { "endpoint": "POST /erp/v1/orders", "count": 1 }, "ttlSeconds": 300 }
```

The BFF sends ERPADM-01 `{ "endpointPattern": "/erp/v1/orders", "httpMethod": "POST", "faultType": "COMMIT_THEN_DROP", "probability": 1, "remainingCount": 1, "ttlSeconds": 300 }` and answers:

```json
{ "armedId": "arm-7", "simId": "SIM-06", "expiresAt": "2026-12-20T10:15:00Z",
  "upstream": [ { "system": "erp", "mechanism": "ERPADM-01" } ] }
```

Show the mechanism label and expiry. Keep the upstream URL, private rule mapping and credentials inside the BFF.
