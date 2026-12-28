# 11 · API Specification (ops-api)

**Status:** v0.1.1 · 14 Dec 2026
**Owner role:** API designer · **Source of truth for:** the ops-api contract (API-01–API-36), management endpoints (MGMT-01–03), API standards, error codes. The mock ERP HTTP contract (ERPAPI, ERPADM) and message contracts are in [12](12-INTEGRATION-DESIGN.md).
**Related:** [05 §3.3 role matrix](05-PRODUCT-REQUIREMENTS.md#3-actors-roles-and-permissions) · [ADR-0010](adr/0010-ops-api-jwt-named-credential.md) · [10 database](10-DATABASE-DESIGN.md) · [14 security](14-SECURITY-ARCHITECTURE.md) · [06 §8 LWC](06-FUNCTIONAL-SPECIFICATION.md)

These are contract specifications with JSON examples, not implemented endpoints. An OpenAPI 3.1 file is generated from the implementation in Slice S6 and must match this document (contract test).

**Private console contract** (local window or AWS demo, [C09 §2](console/C09-CONSOLE-INFRASTRUCTURE-AND-OPERATIONS.md#2-aws-demo-stack)). Operator JWTs may use the opt-in console issuer described in [14](14-SECURITY-ARCHITECTURE.md). Outside the ops inventory, POST `/internal/console/permit` requires a dedicated service JWT and {orgId, requestId, operation} with ROLE, QUERY or WRITE. Success returns the request ID and remaining allowance. A rejected charge returns 429. The charge commits in its own short transaction; the REPAIR token is then taken outside any transaction ([13 §2](13-BUSINESS-LOGIC-AND-WORKFLOWS.md#2-concurrency-rules-and-lock-hierarchy), TX-10), and a governor refusal returns the charge before answering 429. POST `/internal/console/feedback` takes {orgId, requestId, status, usage, limited} once within two minutes and returns 204 or 409. Neither endpoint is routed by Caddy.

## 1. Consumers

| Consumer | How | Roles |
|---|---|---|
| LWC Sync Monitor (CMP-14) | Apex `SyncMonitorController` → Named Credential `SyncBridge_OpsApi` | SB_VIEWER, SB_OPERATOR, SB_ADMIN |
| The owner during development | `curl`/REST client with a token minted by the local test key (profile `local-auth`) | any |
| k6, ZAP, integration tests | Test tokens | any |

## 2. API standards

### 2.1 Transport and format
| Topic | Rule |
|---|---|
| Base URL | `https://<ops-domain>/api/v1` (domain: open question in [22](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md)); TLS 1.2+ only, terminated by Caddy (A) or ALB (B) |
| Media types | Requests and responses `application/json; charset=utf-8`; errors `application/problem+json` |
| Field names | `camelCase`; enums `UPPER_SNAKE_CASE`; IDs as strings |
| Time | ISO-8601 UTC with `Z`, millisecond precision (`2026-12-12T09:41:07.123Z`) |
| Money | `{ "amountMinor": 13220000, "currency": "INR" }` |
| Caching | `Cache-Control: no-store` on every response |
| CORS | Disabled (server-to-server only) |
| Request size | ≤ 64 KB body; larger → `413` |
| Latency target | p95 ≤ 500 ms for reads, ≤ 1 s for mutations (NFR, measured with k6 in S7); Apex callout timeout set to 10 s |

### 2.2 Headers
| Header | Direction | Required | Rule |
|---|---|---|---|
| `Authorization: Bearer <jwt>` | request | all `/api/v1/**` | ADR-0010 validation |
| `X-Correlation-Id` | both | optional in request | UUID; generated if absent; always echoed in the response and in every log line |
| `Idempotency-Key` | request | **all POST and PUT** | UUID; 24-hour window per principal (ENT-19); missing → `400 idempotency-key-missing`; a rejected request stores nothing, so its key can be used again |
| `X-SB-Actor-Id`, `X-SB-Actor-Name` | request | all mutations | Salesforce User ID (18 chars) and username, set by Apex; missing → `400 actor-missing` |
| `X-SB-Masked: true` | response | when masking applied | Viewer responses |
| `Retry-After` | response | with 429 and 503 | Seconds |
| `Location` | response | with 202 for created runs | URL of the run |

### 2.3 Authentication and authorisation
Bearer JWT signed by the Salesforce org (RS256), `iss` = org ID, `aud` = `syncbridge-ops-api`, `sub` ∈ {`sb-viewer`, `sb-operator`, `sb-admin`} mapped to roles. Unmapped paths are denied. Per-endpoint roles below follow [05 §3.3](05-PRODUCT-REQUIREMENTS.md#3-actors-roles-and-permissions).

### 2.4 Pagination, filtering and sorting
- Cursor pagination on every list: `?limit=` (1–100, default 50) and `?cursor=` (opaque base64url of the last row's sort key and ID). Response: `{ "items": [...], "nextCursor": "…" | null }`.
- Filters are exact-match query parameters listed per endpoint; time ranges use `from` (inclusive) and `to` (exclusive). Unknown parameters → `400 validation-failed`.
- Sort order is fixed per endpoint (newest first unless stated), so cursors stay stable.

### 2.5 Mutations
- Every mutation body contains `reason` (10–500 characters, trimmed) except where noted.
- Version-sensitive mutations carry `expectedVersion`; mismatch → `409 conflict-changed` with the current version in the problem body.
- Asynchronous work returns `202 Accepted` with the created resource and `Location`.
- Each mutation writes an audit event (ENT-18) whether it succeeds, is rejected or fails. A request refused before it reaches the action (authentication, role, rate limit, missing headers, body validation) is not an action and is not audited; 401/403 are logged and counted (docs/14 §10).
- Recovery mutations also accept `?dryRun=true`, which changes nothing (§2.10).

### 2.6 Masking
For `SB_VIEWER`: address lines become `••• <last 2 chars>`, postal codes `•••`, payload and value objects replace string leaves with masks, emails and phone numbers are removed. Operators and admins see unmasked values. Masking happens in the ops layer, after authorisation, from a single `PiiMaskingPolicy`. Implementation (T-6.3, `ops.application.Masking`): value objects (`base`, `salesforce`, `erp`, `pending`, `fields`, `body`, `details`, `before`, `after`, `payload`, `context`, `attributes`, resolved and custom values) are masked as trees; free text (`reason`, `outcomeNote`, `failureReason`, `errorDetail`, `errorMessage`, `summary` …) loses e-mail addresses and phone numbers; IDs, statuses and counts stay readable.

### 2.7 Rate limits
Per principal (`sub` + actor ID): 60 reads per minute and 20 mutations per minute (in-process token bucket; Topology B accepts per-instance limits). Exceeded → `429 rate-limited` with `Retry-After`.

### 2.8 Versioning
URL major version (`/api/v1`). Additive changes (new fields, endpoints, enum values documented as extensible) are non-breaking; clients ignore unknown fields. Breaking changes require `/api/v2` and an ADR. Enums marked *extensible* may gain values.

### 2.9 Error model (RFC 9457)
```json
{
  "type": "urn:syncbridge:problem:invalid-state",
  "title": "Operation not allowed in the current state",
  "status": 409,
  "detail": "Saga 0193b8e2-7d02-7b3c-8d11-5a6b7c8d9e01 passed its pivot step CONFIRM_ORDER; compensation is not allowed.",
  "instance": "/api/v1/sagas/0193b8e2-7d02-7b3c-8d11-5a6b7c8d9e01/compensation",
  "code": "invalid-state",
  "correlationId": "0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80",
  "errors": []
}
```

| Code | HTTP | Meaning |
|---|---|---|
| `malformed-json` | 400 | Body is not valid JSON |
| `validation-failed` | 400 | Field errors in `errors[] = {field, message}` |
| `idempotency-key-missing` | 400 | POST/PUT without the header |
| `actor-missing` | 400 | Mutation without actor headers |
| `unauthenticated` | 401 | Missing, invalid or expired token (no detail about why) |
| `forbidden` | 403 | Role not allowed |
| `not-found` | 404 | Unknown ID |
| `method-not-allowed` | 405 | |
| `conflict-changed` | 409 | `expectedVersion` mismatch |
| `invalid-state` | 409 | Action not allowed in the resource's state |
| `request-in-progress` | 409 | Same idempotency key still running |
| `already-running` | 409 | Backfill for the entity or a reconciliation already active |
| `payload-too-large` | 413 | |
| `unsupported-media-type` | 415 | |
| `idempotency-key-reused` | 422 | Same key, different request |
| `rate-limited` | 429 | |
| `internal-error` | 500 | Unexpected; details only in logs |
| `dependency-unavailable` | 503 | Database unavailable; `Retry-After` |

Validation, security and not-found mapping use one `ApiExceptionHandler` with stable codes, with a SyncBridge URN namespace.

### 2.10 Dry-run previews
FR-44. The recovery mutations API-07, 09, 10, 13, 14, 17, 18, 23 and 30 accept `?dryRun=true`. A dry run uses the same roles and the same precondition checks as the real call, but writes nothing: no state change, no outbox row, no `ops_command` row and no audit event. It needs no `Idempotency-Key` and no `reason`, and counts against the read rate limit. It reads only hub state; it never calls the ERP or Salesforce.

| Field | Meaning |
|---|---|
| `allowed` | Whether the real call would be accepted now |
| `blockedBy` | Problem code it would return (`invalid-state`, `conflict-changed`, …) and the blocking item, or `null` |
| `effects` | Ordered list of what the call would do, e.g. "send `ReserveStock` with the original commandId `…`", "write `SB_Sync_Status__c = SYNCED` to 006…" |
| `risk` | `NONE` (no business effect can repeat), `IDEMPOTENT_REPLAY` (an external call repeats with its original key, so the ERP returns the stored result), `MAY_LEAVE_DRIFT` (e.g. skipping an event; a resync is suggested) |
| `riskReason` | One sentence explaining `risk`, e.g. "step CREATE_ORDER already SUCCEEDED for this commandId; the replay will be recorded REPLAYED_STALE" |

```json
{ "dryRun": true, "allowed": true, "blockedBy": null,
  "effects": [ "re-send ReserveStock to syncbridge-erp-commands.fifo with commandId 0193b8e2-7d11-7000-8000-0000000000c3" ],
  "risk": "IDEMPOTENT_REPLAY",
  "riskReason": "The ERP stores the response for this Idempotency-Key, so a reservation already made is returned, not made twice." }
```

## 3. API inventory

| ID | Method | Path | Purpose | Roles | Idempotent | FR / UC |
|---|---|---|---|---|---|---|
| API-01 | GET | `/status` | Health and backlog overview | V, O, A | — | FR-32 · UC-12, J2 |
| API-02 | GET | `/listener/channels` | Channel checkpoints and lag | V, O, A | — | FR-03, FR-32 |
| API-03 | POST | `/backfills` | Start a backfill | O, A | key | FR-04, FR-38 · UC-10 |
| API-04 | GET | `/backfills/{id}` | Backfill progress | V, O, A | — | FR-04 |
| API-05 | GET | `/sync-records` | Search sync records | V, O, A | — | FR-09 · UC-15 |
| API-06 | GET | `/sync-records/{id}` | Sync record detail | V, O, A | — | FR-09 |
| API-07 | POST | `/sync-records/{id}/resync` | Re-sync one record | O, A | key | FR-38 · UC-13 |
| API-08 | GET | `/inbox-events` | List inbox events | V, O, A | — | FR-02, FR-06 |
| API-09 | POST | `/inbox-events/{id}/retry` | Retry a quarantined event | O, A | key | FR-38 |
| API-10 | POST | `/inbox-events/{id}/skip` | Skip a quarantined event | O, A | key | FR-38 |
| API-11 | GET | `/sagas` | List sagas | V, O, A | — | FR-19 · UC-03, UC-04 |
| API-12 | GET | `/sagas/{id}` | Saga with step log | V, O, A | — | FR-19 |
| API-13 | POST | `/sagas/{id}/retry` | Retry the current step | O, A | key | FR-19 |
| API-14 | POST | `/sagas/{id}/compensation` | Force compensation (before pivot) | O, A | key | FR-18, FR-19 |
| API-15 | GET | `/dlq-messages` | List DLQ messages | V (masked), O, A | — | FR-23 · UC-11 |
| API-16 | GET | `/dlq-messages/{id}` | DLQ message detail | V (masked), O, A | — | FR-23 |
| API-17 | POST | `/dlq-messages/{id}/replay` | Replay a DLQ message | O, A | key | FR-23 · UC-11 |
| API-18 | POST | `/dlq-messages/{id}/discard` | Discard a DLQ message | A | key | FR-23 |
| API-19 | GET | `/flows` | Flow states | V, O, A | — | FR-33 |
| API-20 | PUT | `/flows/{flowId}/state` | Pause or resume a flow | O, A | key | FR-33 · UC-12 |
| API-21 | GET | `/conflicts` | List conflict cases | V (masked), O, A | — | FR-13 · UC-09 |
| API-22 | GET | `/conflicts/{id}` | Conflict detail | V (masked), O, A | — | FR-13 |
| API-23 | POST | `/conflicts/{id}/resolution` | Resolve a conflict | O, A | key | FR-13 · UC-09 |
| API-24 | GET | `/field-policies` | List field policies | V, O, A | — | FR-39 |
| API-25 | PUT | `/field-policies/{entity}/{fieldGroup}` | Change a field policy | A | key | FR-39 |
| API-26 | POST | `/reconciliation-runs` | Start a reconciliation | O, A | key | FR-28 · UC-13 |
| API-27 | GET | `/reconciliation-runs` | List runs | V, O, A | — | FR-28 |
| API-28 | GET | `/reconciliation-runs/{id}` | Run detail | V, O, A | — | FR-28 |
| API-29 | GET | `/reconciliation-runs/{id}/diffs` | Diffs of a run | V (masked), O, A | — | FR-28 |
| API-30 | POST | `/reconciliation-diffs/{id}/repair` | Repair a diff | O, A | key | FR-30 |
| API-31 | POST | `/reconciliation-diffs/{id}/dismissal` | Dismiss a diff | O, A | key | FR-30 |
| API-32 | GET | `/governor` | API budget and lanes | V, O, A | — | FR-26 · UC-14 |
| API-33 | GET | `/traces/{correlationId}` | Timeline for a correlation ID | V (masked), O, A | — | FR-35 · UC-15 |
| API-34 | GET | `/audit-events` | Audit log | O, A | — | FR-36 |
| API-35 | PUT | `/governor/share` | Change SyncBridge's API share | A | key | FR-26 |
| API-36 | GET | `/sync-records/{id}/timeline` | Record timeline ("Sync Passport") across all its correlation IDs | V (masked), O, A | — | FR-43 · UC-15 |
| MGMT-01 | GET | `/actuator/health/liveness` | Process alive | none | — | NFR-04 |
| MGMT-02 | GET | `/actuator/health/readiness` | Ready for traffic | none | — | NFR-04 |
| MGMT-03 | GET | `/actuator/prometheus` | Metrics scrape (local profile only, management port) | none (not exposed) | — | NFR-12 |

V = SB_VIEWER, O = SB_OPERATOR, A = SB_ADMIN. All endpoints: auth per §2.3, headers per §2.2, errors per §2.9 plus `401`, `403`, `429`, `500`, `503`; rate limits per §2.7. The endpoint cards below list only what differs.

## 4. Endpoint specifications

### API-01 · GET /status

The additive `settings` block includes integer seconds in `commandRetrySeconds[]`, `eventRetrySeconds[]` and `settleSeconds`.
| Attribute | Value |
|---|---|
| Purpose | One call for the Overview tab: listener, backlogs, DLQ, conflicts, sagas, governor, ERP circuit, flows, last reconciliation |
| Query | — |
| Data sources | ENT-01/02/03/07/08/09/10/12/14/15/17; SQS `GetQueueAttributes` (cached 30 s); ERP circuit state = latest `ERP_CIRCUIT_STATE_CHANGED` system audit event per consumer instance |
| Success | `200` |
| Performance | ≤ 12 indexed aggregate queries; cached 5 s per process |
| Side effects | none |

```json
{
  "generatedAt": "2026-12-12T09:41:07.123Z",
  "listener": {
    "leader": "ip-10-0-1-23:4711:3f9c",
    "channels": [
      { "channel": "/event/SB_Order_Submitted__e", "state": "ACTIVE", "lagSeconds": 2, "lastEventAt": "2026-12-12T09:41:05.004Z" },
      { "channel": "/data/AccountChangeEvent", "state": "ACTIVE", "lagSeconds": 2, "lastEventAt": "2026-12-12T09:38:51.880Z" }
    ]
  },
  "backlogs": {
    "inboxPending": 3, "inboxOldestAgeSeconds": 1, "inboxQuarantined": 0,
    "outboxUnpublished": 1, "outboxOldestAgeSeconds": 0,
    "sfWritesPending": 2, "sfWritesOldestAgeSeconds": 4,
    "erpCommandsVisible": 0, "erpEventsVisible": 0
  },
  "dlq": { "open": 1 },
  "conflicts": { "open": 1 },
  "sagas": { "running": 1, "stuck": 0, "needsAttention": 0 },
  "erpCircuit": [ { "instance": "ip-10-0-1-23:4711:3f9c", "state": "CLOSED", "since": "2026-12-12T08:02:11.000Z" } ],
  "governor": { "state": "NORMAL", "sharePercent": 50, "observedUsed": 2140, "observedMax": 15000 },
  "flows": [ { "flowId": "sf-write", "state": "RUNNING" } ],
  "lastReconciliation": { "runId": "0193b7a1-0000-7000-8000-000000000001", "status": "COMPLETED", "completedAt": "2026-12-11T21:12:40.000Z", "diffsFound": 2 }
}
```

*Implementation (T-6.3):* `erpCommandsVisible` and `erpEventsVisible` are `null` when SQS cannot be asked; `erpCircuit` lists the last transition per instance in the last 7 days (none → `[]`); the 5-second cache is `syncbridge.ops-api.status-cache`.

### API-02 · GET /listener/channels
| Attribute | Value |
|---|---|
| Purpose | Per-channel checkpoint, state, lag and 24-hour counts |
| Success | `200` `{ "items": [ { "channel", "subscriptionState", "replayIdBase64", "lastEventCommitTs", "lastReceivedAt", "lagSeconds", "eventsLast24h", "leaderEpoch" } ] }` (no pagination; 3 items) |
| Notes | Replay IDs shown base64 for diagnostics only; never accepted as input |

### API-03 · POST /backfills
| Attribute | Value |
|---|---|
| Purpose | Start a backfill for an entity and time window (operator recovery, UC-10) |
| Body | `{ "entity": "account" \| "opportunity", "windowStart": ts, "windowEnd": ts, "reason": string }` |
| Validation | `windowStart < windowEnd ≤ now`; window ≤ 30 days; entity in list |
| Success | `202` with the run (`status: PENDING`) and `Location: /api/v1/backfills/{id}` |
| Errors | `409 already-running` (active run for the entity) |
| Side effects | Inserts ENT-04; the backfill worker runs it under the `BACKFILL` lane; waits if flow `backfill` is paused |
| Audit | `BACKFILL_REQUESTED` |

```json
// request
{ "entity": "account", "windowStart": "2026-12-08T00:00:00Z", "windowEnd": "2026-12-12T09:00:00Z", "reason": "Listener down over the weekend; refill accounts" }
// 202 response
{ "id": "0193b8f0-1111-7aaa-8bbb-000000000004", "entity": "account", "status": "PENDING", "method": "REST_QUERY", "windowStart": "2026-12-08T00:00:00Z", "windowEnd": "2026-12-12T09:00:00Z", "recordsFound": 0, "recordsEnqueued": 0 }
```

### API-04 · GET /backfills/{id}
`200` run as above plus `startedAt`, `completedAt`, `apiCallsUsed`, `errorCode`. `404` unknown.

### API-05 · GET /sync-records
| Attribute | Value |
|---|---|
| Query | `entity`, `sfId`, `erpId`, `correlationId` (matches `last_correlation_id` or any inbox row), `status`, `hasOpenConflict` (bool), `limit`, `cursor` |
| Sort | `updatedAt` desc |
| Success | `200` list of `{ id, entity, sfId, erpId, status, lastSyncedAt, version, openConflicts, blockedInboxEvents }` |

### API-06 · GET /sync-records/{id}
| Attribute | Value |
|---|---|
| Success | `200` record with `groups` (base, Salesforce and ERP values per field group, masked for viewers), `pendingWrites`, `recentInboxEvents` (last 10), `openConflicts` |

```json
{
  "id": "0193b8e2-8a00-7c00-9000-00000000a001", "entity": "account",
  "sfId": "001J000000NwTrAIAQ", "erpId": "C-000045", "status": "ACTIVE", "version": 7,
  "lastSyncedAt": "2026-12-12T09:12:44.512Z",
  "groups": {
    "shipping_address": {
      "policy": "LAST_WRITER_WINS",
      "base": { "street": "14 Harbour Road", "city": "Pune", "state": "MH", "postalCode": "411001", "country": "IN" },
      "salesforce": { "hash": "9c1e…", "sourceTs": "2026-12-12T09:12:40.000Z" },
      "erp": { "hash": "9c1e…", "sourceTs": "2026-12-12T09:12:44.000Z", "version": 4 }
    }
  },
  "pendingWrites": [], "openConflicts": [], "recentInboxEvents": [ { "id": 88231, "source": "SF_CDC", "eventType": "UPDATE", "status": "PROCESSED", "receivedAt": "2026-12-12T09:12:41.010Z" } ]
}
```

### API-07 · POST /sync-records/{id}/resync
| Attribute | Value |
|---|---|
| Purpose | Re-read the record from the authoritative side and re-apply it (operator repair) |
| Body | `{ "direction": "SF_TO_ERP" \| "ERP_TO_SF", "reason": string }` |
| Success | `202` `{ "inboxEventId": 88310, "status": "NEEDS_FETCH", "blockedBy": null }` (the row waits for the gap fetcher, which re-reads the record and stores it as a snapshot event). A repeated request while that row still waits answers `202` with the same `inboxEventId` |
| Behaviour | Inserts a `HUB_COMMAND`/`RESYNC` inbox row for the record's key, so it is processed in order after earlier events; the processor fetches current state (Salesforce via the `REPAIR` lane, or ERP GET) and applies it through normal policy rules. If the record already has a `RESYNC` row waiting for its fetch (`NEEDS_FETCH` and not yet claimed by the gap fetcher), no second row is added: the request joins that row, so any number of resyncs before the fetch cost one Salesforce read (FC-53). Once the fetcher has claimed the row its read may predate the request, so a request then queues a new row. The dry run names the row it would join |
| Errors | `404`; `409 invalid-state` if `status` is `SF_DELETED` |
| Notes | If a quarantined event blocks the key, the response names it in `blockedBy`; the resync runs after the operator retries or skips it. v1 offers `SF_TO_ERP` for `account` and `opportunity`; `ERP_TO_SF`, and records of ERP-owned entities, are `409 invalid-state` naming API-26, since a reconciliation run repairs ERP-owned drift  |
| Audit | `RECORD_RESYNC_REQUESTED`, one per request; a request that joined a waiting row has `"joinedWaiting": true` in its details and the row's correlation ID |

### API-08 · GET /inbox-events
Query: `status`, `source`, `entity`, `entityId`, `correlationId`, `from`, `to`, `limit`, `cursor`. Sort `id` desc. Items: `{ id, source, eventId, entity, entityId, eventType, status, attempts, lastErrorCode, outcomeNote, receivedAt, processedAt, correlationId }`. Payload is not included in lists; `?include=payload` (operator/admin only, masked for viewers → `403` if a viewer asks) returns it.

### API-09 · POST /inbox-events/{id}/retry
| Attribute | Value |
|---|---|
| Body | `{ "reason": string }` |
| Precondition | `status = QUARANTINED` |
| Effect | `status → RECEIVED`, `attempts → 0`, `next_attempt_at → now`; the event is head of its key, so processing resumes for that record |
| Success | `200` updated event |
| Errors | `409 invalid-state` (any other status) |
| Audit | `INBOX_EVENT_RETRIED` |

### API-10 · POST /inbox-events/{id}/skip
Same as API-09 but `status → SKIPPED`; response includes `"warning": "Later events for this record will now be applied; run a resync or reconciliation to check for drift."` Audit `INBOX_EVENT_SKIPPED`. For a Salesforce event of an account or opportunity with a sync record, the skip also queues the API-07 resync in the same transaction and returns it as `resync` (FR-38; audit `RECORD_RESYNC_REQUESTED`); otherwise `resync` is `null`.

### API-11 · GET /sagas
Query: `status`, `stuck` (bool: deadline passed or `NEEDS_ATTENTION`), `businessKey`, `correlationId`, `from`, `to`, `limit`, `cursor`. Sort `updatedAt` desc. Items: `{ id, sagaType, businessKey, status, currentStep, pivotPassed, failureReason, stepDeadlineAt, startedAt, updatedAt, correlationId }`.

### API-12 · GET /sagas/{id}
```json
{
  "id": "0193b8e2-7d02-7b3c-8d11-5a6b7c8d9e01", "sagaType": "ORDER", "businessKey": "006J000000NwTrAIAV",
  "status": "RUNNING", "currentStep": "RESERVE_STOCK", "pivotPassed": false, "version": 5,
  "context": { "erpCustomerId": "C-000045", "erpOrderId": "SO-000123", "total": { "amountMinor": 13220000, "currency": "INR" }, "lineCount": 2 },
  "steps": [
    { "step": "ENSURE_CUSTOMER", "attempt": 1, "status": "SUCCEEDED", "commandId": "0193b8e2-7d10-7000-8000-0000000000c1", "dispatchedAt": "2026-12-12T09:41:05.300Z", "completedAt": "2026-12-12T09:41:05.910Z" },
    { "step": "CREATE_ORDER", "attempt": 1, "status": "SUCCEEDED", "commandId": "0193b8e2-7d11-7000-8000-0000000000c2", "completedAt": "2026-12-12T09:41:06.700Z" },
    { "step": "RESERVE_STOCK", "attempt": 2, "status": "DISPATCHED", "commandId": "0193b8e2-7d12-7000-8000-0000000000c3", "errorCode": null }
  ],
  "correlationId": "0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80"
}
```

### API-13 · POST /sagas/{id}/retry
| Attribute | Value |
|---|---|
| Body | `{ "reason": string, "expectedVersion": int }` |
| Precondition | `status = NEEDS_ATTENTION`, or `RUNNING`/`COMPENSATING` with `step_deadline_at` passed |
| Effect | New step-log attempt for `current_step` **with the same `commandId`** (ERP dedups), new outbox row, deadline reset; status back to `RUNNING` or `COMPENSATING` |
| Errors | `409 invalid-state` (terminal), `409 conflict-changed` |
| Audit | `SAGA_STEP_RETRIED` |

### API-14 · POST /sagas/{id}/compensation
| Attribute | Value |
|---|---|
| Body | `{ "reason": string, "expectedVersion": int }` |
| Precondition | `pivotPassed = false` and status `RUNNING` or `NEEDS_ATTENTION` |
| Effect | `status → COMPENSATING`; compensations for completed steps queued in reverse (C3, C2, C0) |
| Errors | `409 invalid-state` with detail "passed its pivot" (example in §2.9) |
| Audit | `SAGA_COMPENSATION_FORCED` |

### API-15 · GET /dlq-messages
Query: `queue` (`commands` \| `events`), `status`, `messageType`, `from`, `to`, `limit`, `cursor`. Items: `{ id, queue, messageType, messageGroupId, status, receiveCount, lastFailureCode, ingestedAt, correlationId }`.

### API-16 · GET /dlq-messages/{id}
Item plus `body` (masked for viewers), `attributes`, `failures` (from ENT-13 for the same command ID), `actionedBy`, `actionReason`.

### API-17 · POST /dlq-messages/{id}/replay
| Attribute | Value |
|---|---|
| Body | `{ "reason": string }` |
| Precondition | `status = NEW` |
| Effect | One transaction: `status → REPLAY_REQUESTED`, outbox row to the original queue with a new `message_id` and the **original `commandId`**, header `replayOf = <dlq id>`. When the replayed message is processed the consumer sets `REPLAYED` or `REPLAYED_STALE` |
| Success | `202` `{ "id": "…", "status": "REPLAY_REQUESTED", "replayMessageId": "…" }` |
| Errors | `409 invalid-state` |
| Audit | `DLQ_REPLAYED` |

### API-18 · POST /dlq-messages/{id}/discard
`SB_ADMIN` only. Body `{ "reason": string }` (≥ 10 chars). `NEW → DISCARDED`. Response warns that the affected record may now differ between systems. Audit `DLQ_DISCARDED`.

### API-19 · GET /flows
`200 { "items": [ { "flowId", "state", "reason", "changedBy", "changedAt", "version", "effect" } ] }` — `effect` is the human sentence from [06 §5](06-FUNCTIONAL-SPECIFICATION.md#5-flows-and-kill-switches).

### API-20 · PUT /flows/{flowId}/state
| Attribute | Value |
|---|---|
| Path | `flowId` ∈ the seven flows; unknown → `404` |
| Body | `{ "state": "PAUSED" \| "RUNNING", "reason": string, "expectedVersion": int }` |
| Effect | Updates ENT-17; workers see it within 2 s (cache TTL) |
| Success | `200` flow |
| Errors | `409 conflict-changed`; setting the current state again → `200` (no-op, audited as `NO_CHANGE`) |
| Audit | `FLOW_PAUSED` / `FLOW_RESUMED` |

```json
{ "state": "PAUSED", "reason": "ERP maintenance window 10:00-10:30", "expectedVersion": 3 }
```

### API-21 · GET /conflicts
Query: `status` (default `OPEN`), `entity`, `caseType`, `limit`, `cursor`. Sort `createdAt` asc (oldest first, a work queue).

### API-22 · GET /conflicts/{id}
```json
{
  "id": "0193b8f2-0000-7000-8000-00000000cc01", "caseType": "FIELD_CONFLICT", "status": "OPEN",
  "entity": "account", "fieldGroup": "shipping_address", "syncRecordId": "0193b8e2-8a00-7c00-9000-00000000a001",
  "strategyApplied": "LAST_WRITER_WINS", "skewMs": 640, "version": 1,
  "base":       { "street": "14 Harbour Road", "city": "Pune", "postalCode": "411001", "country": "IN" },
  "salesforce": { "street": "22 Mill Lane",    "city": "Pune", "postalCode": "411002", "country": "IN", "sourceTs": "2026-12-12T10:02:11.120Z" },
  "erp":        { "street": "7 Station Road",  "city": "Pune", "postalCode": "411001", "country": "IN", "sourceTs": "2026-12-12T10:02:11.760Z" },
  "createdAt": "2026-12-12T10:02:12.400Z"
}
```

### API-23 · POST /conflicts/{id}/resolution
| Attribute | Value |
|---|---|
| Body | `{ "resolution": "TAKE_SALESFORCE" \| "TAKE_ERP" \| "CUSTOM" \| "NO_ACTION", "customValues": {…} (CUSTOM only), "reason": string, "expectedVersion": int }` |
| Validation | `customValues` must contain exactly the group's fields and pass canonical validation; `NO_ACTION` only for `ORDER_*` cases |
| Effect | One transaction: case `RESOLVED`; `sync_record` base := chosen values (version check); a `sf_write_request` (LIVE lane) and/or an `UpsertCustomerAddress` command to each side whose value differs |
| Errors | `409 conflict-changed` (case or record moved on), `409 invalid-state` (not OPEN) |
| Audit | `CONFLICT_RESOLVED` with before/after (masked) |

```json
{ "resolution": "TAKE_ERP", "reason": "Customer phoned the warehouse with the new address", "expectedVersion": 1 }
```

### API-24 · GET /field-policies
`200 { "items": [ { "entity", "fieldGroup", "fields", "strategy", "sourceOfTruth", "direction", "skewToleranceMs", "enabled", "version", "updatedBy", "updatedAt" } ] }`.

### API-25 · PUT /field-policies/{entity}/{fieldGroup}
| Attribute | Value |
|---|---|
| Roles | SB_ADMIN |
| Body | `{ "strategy", "sourceOfTruth", "direction", "skewToleranceMs", "enabled", "reason", "expectedVersion" }` |
| Validation | `SOURCE_OF_TRUTH` requires `sourceOfTruth`; `skewToleranceMs` 0–60,000; `fields` not changeable via API (migration only) |
| Effect | Update ENT-06; visible to all processes within 30 s (cache) |
| Errors | `404` unknown group; `409 conflict-changed` |
| Audit | `POLICY_CHANGED` |

### API-26 · POST /reconciliation-runs
Body `{ "scope": ["account","opportunity","product","price"], "reason": string }`. `202` run with `Location`. `409 already-running`. Audit `RECONCILIATION_REQUESTED`. The run is opened `RUNNING` in the request's transaction and executed after commit on a background thread, so the response never waits for Salesforce or the ERP.

### API-27 · GET /reconciliation-runs · API-28 · GET /reconciliation-runs/{id}
List sorted `startedAt` desc; detail includes counters by `diffType` and status.

### API-29 · GET /reconciliation-runs/{id}/diffs
Query `status`, `diffType`, `entity`, `limit`, `cursor`. Items: `{ id, entity, sfId, erpId, diffType, fieldGroup, details (masked), repairAction, autoRepairable, status }`. A repair whose Salesforce write failed has `details.repairFailure` `{ code, message, at }`: Salesforce's error code and its PII-masked message (FC-46); the Sync Monitor shows it in the Diffs table's Failure column.

### API-30 · POST /reconciliation-diffs/{id}/repair
| Attribute | Value |
|---|---|
| Body | `{ "reason": string }` |
| Precondition | `status IN (OPEN, REPAIR_FAILED)`, `repairAction <> NONE` |
| Effect | Queues the repair: `WRITE_TO_SALESFORCE` → write request (REPAIR lane); `SEND_TO_ERP` → outbox command; `START_SAGA` → order saga from a fresh Salesforce read; `RELEASE_RESERVATION` → `ReleaseReservation` command. `status → REPAIR_QUEUED`; when the write or command succeeds `REPAIR_APPLIED`, then post-repair verification (FR-45) sets `REPAIRED` or `REPAIR_FAILED` |
| Notes | Allowed while flow `reconciliation-repair` is paused (the pause stops only automatic repairs). The repair re-reads both systems, so it runs outside the TX-09 transaction: the `ops_command` claim commits first (`IN_PROGRESS`), the response is stored when the repair returns, and a rejected repair deletes the claim so its key can be used again; an `IN_PROGRESS` claim older than 10 minutes can be taken over. v1 repairs `WRITE_TO_SALESFORCE`, `START_SAGA`, and two-way groups through a conflict case; `SEND_TO_ERP` and `RELEASE_RESERVATION` are `409 invalid-state` (resolve in the ERP, then API-31) |
| Audit | `DIFF_REPAIR_REQUESTED` |

### API-31 · POST /reconciliation-diffs/{id}/dismissal
Body `{ "reason": string }`; `OPEN → DISMISSED`. Audit `DIFF_DISMISSED`.

### API-32 · GET /governor
```json
{
  "state": "LIVE_ONLY", "sharePercent": 50, "pausedUntil": null,
  "observed": { "used": 6420, "max": 15000, "at": "2026-12-12T11:00:02.000Z", "remainingOfShare": 1080, "remainingOfSharePercent": 14.4 },
  "lanes": [
    { "lane": "LIVE", "tokens": 41.5, "capacity": 200, "refillPerSecond": 0.0125, "acquiring": true },
    { "lane": "REPAIR", "tokens": 0, "capacity": 100, "refillPerSecond": 0.0052, "acquiring": false },
    { "lane": "BACKFILL", "tokens": 0, "capacity": 50, "refillPerSecond": 0.0031, "acquiring": false }
  ]
}
```

### API-33 · GET /traces/{correlationId}
| Attribute | Value |
|---|---|
| Purpose | Ordered timeline of everything that happened under one correlation ID (UC-15) |
| Sources | ENT-01, 07, 08, 10, 11, 12, 13, 14, 16, 18 |
| Limits | ≤ 500 entries, oldest first; `truncated: true` if more |
| Success | `200` `{ "correlationId", "entries": [ { "at", "kind", "ref", "summary", "status" } ], "truncated": false }` |

```json
{
  "correlationId": "0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80",
  "entries": [
    { "at": "2026-12-12T09:41:05.004Z", "kind": "INBOX_RECEIVED", "ref": "inbox:88301", "summary": "SB_Order_Submitted__e for 006J000000NwTrAIAV", "status": "RECEIVED" },
    { "at": "2026-12-12T09:41:05.120Z", "kind": "SAGA_STARTED", "ref": "saga:0193b8e2-7d02-7b3c-8d11-5a6b7c8d9e01", "summary": "Order saga, 2 lines, INR 1,32,200.00", "status": "STARTED" },
    { "at": "2026-12-12T09:41:05.310Z", "kind": "COMMAND_PUBLISHED", "ref": "outbox:5521", "summary": "EnsureCustomer → syncbridge-erp-commands.fifo", "status": "PUBLISHED" },
    { "at": "2026-12-12T09:41:06.700Z", "kind": "SAGA_STEP", "ref": "step:CREATE_ORDER:1", "summary": "ERP order SO-000123 created", "status": "SUCCEEDED" },
    { "at": "2026-12-12T09:41:09.020Z", "kind": "SF_WRITE", "ref": "write:9912", "summary": "Opportunity SB_Sync_Status__c=SYNCED", "status": "SUCCEEDED" }
  ],
  "truncated": false
}
```

### API-34 · GET /audit-events
Roles O, A. Query `targetType`, `targetId`, `actorId`, `action`, `outcome`, `from`, `to`, `limit`, `cursor`. Sort `occurredAt` desc.

### API-35 · PUT /governor/share
| Attribute | Value |
|---|---|
| Roles | SB_ADMIN |
| Body | `{ "sharePercent": 1–90, "reason": string, "expectedVersion": int }` (version of the GLOBAL budget row, exposed as `version` in API-32 for admins) |
| Effect | Updates ENT-09 GLOBAL; refill rates recomputed within 60 s |
| Audit | `GOVERNOR_SHARE_CHANGED` |

### API-36 · GET /sync-records/{id}/timeline
| Attribute | Value |
|---|---|
| Purpose | The full life of one business record across both systems (FR-43, UC-15): the "Sync Passport" |
| Sources | ENT-05 (the record), ENT-01 by `(entity, entity_id)` for its Salesforce and ERP IDs, ENT-20 (duplicates), ENT-10/11 by business key, ENT-12, ENT-08, ENT-14 by the correlation IDs found, ENT-07 by `sync_record_id`, ENT-16 by `(entity, sf_id)`, ENT-18 by target |
| Query | `from`, `to`, `kinds` (comma list), `limit` (1–500, default 200) |
| Limits | ≤ 500 entries, oldest first; `truncated: true` if more |
| Success | `200` `{ "recordId", "entity", "sfId", "erpId", "summary": { "attempts", "duplicatesBlocked", "conflicts", "repairs", "correlationIds", "currentState", "firstSeenAt", "lastSyncedAt" }, "entries": [ { "at", "system", "kind", "ref", "summary", "status", "correlationId" } ], "truncated" }` |
| Masking | As API-33 for viewers |
| Implementation (T-6.3) | Entries are gathered by the record's keys (inbox events under the entity names each side uses: `account`/`customer`, `opportunity`/`sales_order`), its sagas, writes, conflicts, diffs and audit rows, then by every correlation ID found; deduplicated by `ref`. `attempts` counts saga step attempts and Salesforce write requests; `repairs` counts reconciliation diffs; `from`/`to`/`kinds` filter the entries, not the summary |
| Errors | `404` |

```json
{
  "recordId": "0193b8e2-8a00-7c00-9000-00000000b001", "entity": "opportunity",
  "sfId": "006J000000NwTrAIAV", "erpId": "SO-000123",
  "summary": { "attempts": 3, "duplicatesBlocked": 2, "conflicts": 0, "repairs": 0,
               "correlationIds": ["0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80"], "currentState": "SYNCED",
               "firstSeenAt": "2026-12-12T09:41:05.004Z", "lastSyncedAt": "2026-12-12T09:41:09.020Z" },
  "entries": [
    { "at": "2026-12-12T09:41:05.004Z", "system": "SALESFORCE", "kind": "INBOX_RECEIVED", "ref": "inbox:88301", "summary": "Opportunity Closed Won (order event)", "status": "RECEIVED", "correlationId": "0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80" },
    { "at": "2026-12-12T09:41:05.090Z", "system": "HUB", "kind": "DUPLICATE_BLOCKED", "ref": "dup:412", "summary": "Same event delivered again; ignored", "status": "BLOCKED", "correlationId": "0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80" },
    { "at": "2026-12-12T09:41:06.700Z", "system": "ERP", "kind": "SAGA_STEP", "ref": "step:CREATE_ORDER:2", "summary": "Timed out on attempt 1; attempt 2 returned the stored order SO-000123", "status": "SUCCEEDED", "correlationId": "0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80" },
    { "at": "2026-12-12T09:41:09.020Z", "system": "SALESFORCE", "kind": "SF_WRITE", "ref": "write:9912", "summary": "SB_Sync_Status__c = SYNCED", "status": "SUCCEEDED", "correlationId": "0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80" }
  ],
  "truncated": false
}
```

### MGMT-01 / MGMT-02 · Health
Unauthenticated, exposed through the TLS edge for load-balancer and Compose checks, **no details** (`show-details: never`). Liveness: process up. Readiness: database reachable, migrations at expected version, required SSM parameters loaded, and for the `listener` role either `ACTIVE` or `STANDBY` (standby is ready). Response `{ "status": "UP" }` or `503 { "status": "OUT_OF_SERVICE" }`.

### MGMT-03 · Prometheus scrape
Only in profile `local`, on the management port (8081), never published by Caddy/ALB.
