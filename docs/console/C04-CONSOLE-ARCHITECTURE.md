# C04 · Console Architecture

**Status:** Proposed · v0.1.2 · 17 Dec 2026
**Owner role:** Principal architect · **Source of truth for:** console containers and components (CCMP), data flow, the live model, data bindings, the technology stack, repository layout and coding standards
**Related:** [ADR-0021](../adr/0021-console-spa-and-bff.md) · [ADR-0023](../adr/0023-console-live-updates.md) · [C05 interfaces](C05-CONSOLE-INTERFACES.md) · [C06 security](C06-CONSOLE-SECURITY.md) · [07 hub architecture](../07-SYSTEM-ARCHITECTURE.md) · [18 standards](../18-PROJECT-STRUCTURE-AND-STANDARDS.md)

**Local fixture implementation.** The owner approved the browser workspace with a [development-only fixture plugin](../../console/fixtures/plugin.ts). Vite loads it only when serving fixture mode. The web client reads same-origin projections and refreshes its active queries on change notifications. Mock ERP and Hub load independently. The proposed BFF, observer and live security boundaries below remain outstanding.

**Local build.** The Node process serves the SPA and private adapters. A session-bound SSE heartbeat asks visible tabs to refetch mounted Hub and ERP reads every 15 seconds. Salesforce refresh stays explicit. A shared acquisition scheduler across tabs remains pending.

## 1. Context

```mermaid
flowchart LR
    P["Presenter's browser<br/>(console web app)"] -->|"HTTPS, session cookie<br/>REST + SSE"| C["Console container<br/>BFF + static web app"]
    C -->|"OAuth code + PKCE,<br/>REST as the signed-in user"| ORG["Salesforce org<br/>(Developer Edition)"]
    C -->|"ops-api /api/v1<br/>console-signed JWT"| HUB["SyncBridge hub"]
    C -->|"ERP API + admin API<br/>X-ERP-Api-Key"| ERP["Mock ERP"]
    C -.->|"lab only (local)"| TOX["Toxiproxy"]
    ORG -->|"CDC, platform events (Pub/Sub)"| HUB
    HUB -->|"REST writes (governed)"| ORG
    HUB -->|"Outbox → SQS FIFO"| CONSUMER["Hub command consumer"]
    CONSUMER -->|"ERP adapter · HTTP"| ERP
    ERP -->|"SQS FIFO events"| HUB
    C -->|"Private permit and usage feedback · proposed CHG-10"| HUB
    TOX -.-> HUB
```

The console adds one deployable application. The command consumer runs inside Hub. The existing command and event paths stay intact. CHG-10 is a proposed access-control contract.

## 2. Containers

| Container | Contents | Runs where | Talks to |
|---|---|---|---|
| **console** (new, one image `syncbridge-console`) | Node.js process: the BFF (Fastify) and the built web app served as static files under `/console/` | Local Compose; AWS Compose host beside the hub | Org (HTTPS), hub (internal HTTP, ops-api), mock ERP (internal HTTP), Toxiproxy (local only) |
| **toxiproxy** (new, local Compose profile `lab` only) | Shopify Toxiproxy with three proxies: `sqs`, `postgres`, `erp` | Laptop only | Sits between the hub and ElasticMQ, PostgreSQL, mock ERP when the lab profile is on |
| Browser | The web app (React) | Presenter's machine | The console container only |

Why one container and not separate web and API containers: the web app is static after the build; serving it from the BFF avoids a second process, a second route and cross-origin rules (same origin, so cookies stay `SameSite=Strict` and there is no CORS configuration). ADR-0021 compares the alternatives.

## 3. Request paths

| Path | Example | Notes |
|---|---|---|
| Browser → BFF → governed org call | Create draft | Obtain CHG-10 permit, call as user once, submit quota feedback. No network calls inside a transaction. |
| Browser → BFF → hub | Replay a DLQ message | BFF mints a 2-minute token for the user's role (`iss` `syncbridge-console`), adds actor headers from the Salesforce identity, `Idempotency-Key` per user action |
| Browser → BFF → ERP | Ship an order | BFF holds the ERP API key; only allow-listed operations ([C06 §6](C06-CONSOLE-SECURITY.md#6-upstream-allow-lists)) |
| BFF observer → hub → browsers | Live view | One poll loop for all browsers, as principal `sb-viewer` with actor `console-observer`; diffs pushed over SSE ([§5](#5-the-live-model)) |
| BFF → hub (as user) | Inspector evidence, eligible dry runs | On demand under the user's own role and rate bucket |

## 4. Components

Web app (`console/web`) and BFF (`console/bff`) components, plus the shared contract package.

| ID | Component | Lives in | Responsibility | Depends on | Must not |
|---|---|---|---|---|---|
| CCMP-01 | App shell and router | web | Safe deep links, application switcher, independent lazy entry points, banner, session and route error boundaries | CCMP-09 | Depend on Playground state |
| CCMP-02 | Playground | web | Three-panel layout, record focus, cross-panel highlighting | CCMP-03–07, 09 | Hold business state |
| CCMP-03 | Salesforce panel | web | Accounts, Opportunities, products; create order, Closed Won, address edit forms | CCMP-09 | Imitate Lightning branding |
| CCMP-04 | Mock ERP | web | Warehouse navigation, worklists, record details, forms, read-back and compact ERP components | CCMP-09 | Import Hub or Playground pages |
| CCMP-05 | SyncBridge Hub | web | Operations navigation, triage, queues, recovery, health, canvas and experiments | CCMP-06, 07, 09 | Import ERP or Playground pages |
| CCMP-06 | Timeline and inspector | web | Record and trace timelines, permitted evidence, versioned action reviews | CCMP-09 | Treat a summary as structured evidence |
| CCMP-07 | Failure simulator UI | web | Catalogue, parameter controls, presets, active faults | CCMP-09 | Offer a control the catalogue (CAPI-50) did not return |
| CCMP-08 | Scenario runner UI | web | Step rail, checkpoint state, explanations, presenter prompts | CCMP-09 | Decide a checkpoint itself (the BFF does) |
| CCMP-09 | Live store | web | TanStack Query cache for REST; SSE client with `Last-Event-ID` resume; staleness per source | CCMP-19 | Poll upstream systems |
| CCMP-10 | HTTP server and session | bff | Fastify server, static files, sessions, CSRF, security headers, error mapping (RFC 9457), correlation IDs | CCMP-11–18 | — |
| CCMP-11 | Salesforce adapter | bff | OAuth, session token, governed role check and delegated requests, allowance display | CCMP-12 for CHG-10 | Hold integration credentials or skip a permit |
| CCMP-12 | Hub adapter | bff | Token minting (console issuer), allow-listed ops-api calls, private permit and feedback, budgets, supported previews | — | Call a hub path outside the allow-list |
| CCMP-13 | ERP adapter | bff | ERP API key, allow-listed ERP and admin calls | — | Expose a generic proxy |
| CCMP-14 | Observer and stream | bff | Poll schedule within the budget, diffing, SSE fan-out, snapshots for reconnects | CCMP-12, 13 | Exceed CNFR-04 |
| CCMP-15 | Simulator engine | bff | Exclusive run, ownership, expiry verification, read-only reconciliation after restart and scoped cleanup | CCMP-11, 12, 13, 17 | Claim unknown effects or issue global deletes |
| CCMP-16 | Scenario engine | bff | Loads `scenarios/*.yaml`, runs steps, evaluates checkpoints against observer data | CCMP-14, 15, 11–13 | Pass a checkpoint on time alone |
| CCMP-17 | Lab adapter | bff | Toxiproxy HTTP API; created only when `CONSOLE_MODE=local` and `CONSOLE_LAB=true` | — | Exist in the `demo` configuration |
| CCMP-18 | Evidence store | bff | Serves recorded proofs bundled at build time from `console/proofs/` | — | Mix recorded entries into live streams |
| CCMP-19 | Contracts | shared | TypeScript types and zod schemas for the console API, SSE events and the upstream responses the BFF reads | — | Import from web or bff |

### 4.1 Module rules (enforced in CI by dependency-cruiser, CNFR-13)

1. `web` and `bff` both depend on `shared`; never on each other.
2. Inside `bff`, only adapters (CCMP-11, 12, 13, 17) make network calls; engines (14, 15, 16) call adapters.
3. Inside `web`, only CCMP-09 calls the console API.
4. Nothing imports test fixtures from production code.
5. CCMP-17 is imported only through the factory that checks the mode.

### 4.2 Application boundaries

```mermaid
flowchart TD
    Router[Session and application switcher] --> Warehouse[Mock ERP routes]
    Router --> Ops[SyncBridge Hub routes]
    Router --> Demo[Optional Playground]
    Warehouse --> ERP[ERP record and action components]
    Ops --> Investigation[Hub worklists and inspector]
    Demo --> ERP
    Demo --> Investigation
    Demo --> Sales[Salesforce sales panel]
    ERP --> Client[Role-scoped API and live store]
    Investigation --> Client
    Sales --> Client
    Client --> BFF[One console BFF]
```

Each root owns routes, layouts, forms, pending actions, focus and error recovery. Only import public feature components into Playground. Route tests forbid imports of sibling page trees and cross-application state singletons. A fresh visit starts with session and that page's reads. The unused app does not mount, load bundles or start polling. Cancel unused reads, never infer cancellation of a submitted write. Invalidate affected queries on verified actions.

Use typed links containing only validated record references. Order ID, Opportunity ID, sync record ID and correlation ID have distinct types. No match means no link. Preserve the original page when a cross-link fails. A valid session can still read ERP during an ops outage or Hub during an ERP outage. Shared sign-in, governor-dependent revalidation and deployment remain common failure domains. A failed revalidation ends both sessions in that browser.

## 5. The live model

[ADR-0023](../adr/0023-console-live-updates.md) decides this. In short:

**Observer schedule.** The ops-api allows 60 reads a minute per principal ([11 §2.7](../11-API-SPECIFICATION.md#27-rate-limits)). The observer uses one principal and spends at most 55 a minute *(proposed split)*:

| Source | ops-api call | Interval | Reads/min |
|---|---|---|---|
| Status: backlogs, DLQ, circuit, governor summary, flows, listener | API-01 | 5 s | 12 |
| Focused transaction (only while one is focused) | API-33 for its correlation | 2 s; 5 s after 60 s with no change | ≤ 30 |
| Rotating detail, API-12, 15, 21, 32, 19, 27 | one call per tick | 5 s per slot, about 30 s per source before multi-focus sharing | 12 |
| **Total** | | | **≤ 54** |

The observer uses `sb-viewer` and emits role-safe facts only. Actor-scoped, on-demand reads fetch permitted details and API-08 source evidence. Budget those separately under the actual upstream principal. Never silently use the user's bucket to increase observer throughput. Locally the observer signs as `sb-viewer` for a presenter whose stream is open; the hub keys its read bucket by subject and actor, so the observer's bucket is separate from an operator's or admin's own reads but shared with a viewer's. Count retries and reconnects against the same caps. A 429 slows the affected source.

With no Hub subscribers idle at API-01 every 30 s at most. Deduplicate identical focus and rotate distinct correlations within the 30-read slot. Show effective cadence. Poll only visible ERP summaries at most every five seconds, sharing identical authorised reads. Refresh detail on selection and write-back. Org reads are explicit, budgeted checkpoint reads or session checks.

**Diffing and freshness.** Use typed CEVT events with per-source fetch time, upstream generation time when supplied, and a heartbeat carrying unchanged-source freshness. A heartbeat cannot refresh stale business data. The proposed p95 ≤3 s covers one queryable API-33 fact at full cadence through live-store receipt. Measure API-01 cache age, slower rotating detail, rate-limit delays and paced render lag separately.

**Paced playback.** A whole saga can finish in 3.3 s, faster than a person can follow. The web app queues incoming transitions and plays them in order with a minimum of 400 ms each *(proposed)*, always printing the real timestamps; presentation mode can switch to real time. Pacing changes when a transition is drawn, never its order or content.

**Reconnects.** Follow C05 §3. Use a bounded ring (500 frames proposed) partitioned by authorisation and selection. Never replay across tabs or runs. Reconnect from the last eligible cursor or replace from a snapshot. Do not assume the snapshot can reconstruct every intermediate transition.

## 6. State, and what the console never stores

| State | Where | Lost on BFF restart? | Rebuilt from |
|---|---|---|---|
| Sessions (user, role, Salesforce tokens) | BFF memory | Yes, users sign in again | — |
| Observer cache and event ring buffer | BFF memory | Yes | Next poll |
| Active effects and operation keys | BFF memory | Yes, ownership is lost | Re-read sources for display only. Original expiry remains upstream. Block contested runs. Never infer owners from seed values. |
| Scenario runs | BFF memory | Yes; the run page says the run ended with the restart | — |
| Recorded proofs | Image files | No | Build |
| Business data | Never in the console | — | Org, Hub and ERP |
| Delegated call allowance | Salesforce module in Hub, CHG-10 proposed | No | Authoritative governor plus rolling charge history |

The console keeps no database and writes no files at run time. A second console instance would keep its own sessions; one instance is the plan (CNFR-10).

## 7. Data bindings: what each visual is drawn from

CNFR-01 requires every live visual state to come from a field a system returned. This table is the contract; CTS-020–023 test it with recorded upstream responses.

| Visual | State shown | Source field | Call |
|---|---|---|---|
| Platform event or CDC | source, entity, processed state | API-08 `source`, `status`, event ID, correlation, matched reference | API-08, corresponding API-33 entry |
| Inbox | pending, quarantined | `backlogs.inboxPending`, `inboxQuarantined` | API-01 |
| Saga | step status, attempt, command ID where returned | step detail, trace for context only | API-12 |
| Outbox → SQS | pending or published | `COMMAND_PUBLISHED` kind requires `status=PUBLISHED` before movement. PENDING stays in outbox. No receipt time. | API-33 |
| Queue depth badges | approximate depth | queue counters (cached 30 s by the hub) | API-01 |
| Circuit | latest per-instance observation or unknown | `erpCircuit` entries when present | API-01 |
| ERP order | lines, status, reservation | Selected order detail | ERPAPI-05 via CAPI-22 |
| Salesforce writer | actual returned write status | correlated write entry, final state verified by org read | API-33, CAPI-11/13 |
| Salesforce panel status | `SB_Sync_Status__c`, ERP order fields | the org's record | SOQL (CAPI-10–13) |
| DLQ badge | open count | `dlq.open` | API-01 |
| Governor lanes | tokens, state per lane | lane rows | API-32 |
| Flow switches | RUNNING / PAUSED, who, why | flow rows | API-19 |
| Conflict card | base, Salesforce, ERP values | conflict case | API-22 |
| Drift table | diffs and repair status | diffs | API-29 |
| Active effects | observed state and known expiry | rule ID, flow version, share, toxic and owned registry | ERPADM-02, API-19, API-32, lab |
| Timing banner | retry delays, settle | settings block (CHG-02) | API-01 |

**Evidence rules.** [OpsReads.trace](../../syncbridge-hub/src/main/java/dev/syncbridge/ops/application/OpsReads.java) returns only `at`, `kind`, `ref`, `summary` and `status` per entry. Never parse summary to infer source, command ID or duration. Distinguish saga attempt, HTTP try and queue delivery. Display “unknown” for absent data. A DLQ count does not establish alarm state. Keep aggregate health separate from the selected record.

Resolve sync record via API-05/06, then use API-36 entries with `correlationId` and `at` for observed history. Preserve original order on tied times. If `truncated` (up to 500 entries), flag the gap and offer a narrower API-36 time window. Never assume the summary ID list is newest-first. A new Opportunity may have no link yet. Use verified submission correlation if present or API-11 `businessKey`, with explicit selection on ambiguity. Use server timestamps for duration only when endpoints are comparable. Mark incomplete ranges.

```mermaid
sequenceDiagram
    participant T as Authorised tab
    participant B as BFF
    participant H as Hub ops API
    T->>B: Open stream and select focus
    B->>H: Resolve record and timeline or saga by business key
    B-->>T: Scoped snapshot and generation
    loop Within shared budget
        B->>H: Status, focused trace or rotating detail
        H-->>B: Observed fields and timestamps
        B-->>T: Masked diff or freshness heartbeat
    end
    T->>B: Reconnect with cursor
    B-->>T: Eligible replay or fresh snapshot
```

## 8. Repository layout and coding standards

```text
console/                         # new top-level folder (CHG-09 adds it to CI)
├── package.json                 # npm workspaces: web, bff, shared; scripts: lint, typecheck, test, build, e2e
├── Dockerfile                   # multi-stage: build web + bff, run on a distroless Node image
├── web/                         # React + TypeScript + Vite
│   └── src/{app,playground,salesforce,erp,hub,timeline,simulator,scenarios,settings,live}/
├── bff/                         # Fastify + TypeScript
│   └── src/{server,session,salesforce,hub,erp,observer,simulator,scenarios,lab,proofs,config}/
├── shared/                      # contracts: types + zod schemas
├── scenarios/                   # SCN-01…12 as YAML (data, reviewed like code)
├── proofs/                      # recorded timelines for SIM-18…21 (scrubbed, with date and commit)
├── e2e/                         # Playwright tests
└── .dependency-cruiser.cjs      # module rules of §4.1
deploy/compose/compose.console.yaml   # console service (both modes)
deploy/compose/compose.lab.yaml       # toxiproxy and the hub's proxied addresses (local only)
```

Standards (extending [18 §5](../18-PROJECT-STRUCTURE-AND-STANDARDS.md#5-coding-standards) to TypeScript):

- TypeScript `strict`, `noUncheckedIndexedAccess`; no `any` outside generated types; ESLint (typescript-eslint strict, react-hooks, jsx-a11y) and Prettier; no default exports in `bff`.
- Every upstream response is parsed with its zod schema at the adapter boundary; unknown fields are ignored (the ops-api is additive, [11 §2.8](../11-API-SPECIFICATION.md#28-versioning)).
- Money as integer minor units with a currency, formatted only in the web app; times as ISO-8601 UTC strings from upstream, formatted only in the web app.
- Time from an injectable clock in the BFF (observer, TTLs, sessions), so tests use a fake clock; no real sleeps in tests.
- Configuration typed and validated at start (zod over `process.env`); the process refuses to start with an invalid or missing value, as the hub does.
- Logging: pino JSON lines with `correlationId`, `sessionId` hash, `route`, `upstream`, `status`, `durationMs`; never tokens, keys, cookies or unmasked addresses.
- Accessibility rules of [C07 §6](C07-CONSOLE-UX-AND-VISUAL-DESIGN.md#6-accessibility) are part of review.

## 9. Technology stack

Versions are pinned by a compatibility spike (CT-1.1), as T-1.2 did for the hub; the table states the line chosen at planning time.

| Concern | Choice | Why | Alternative considered |
|---|---|---|---|
| Web framework | React (current major) + TypeScript | Widely known, mature accessibility tooling, Testing Library | Svelte, Vue: smaller ecosystems for the reviewers this is for |
| Build | Vite | Fast dev server with a proxy to the BFF; static output | Next.js: brings a server runtime the BFF already is |
| Server state | TanStack Query | Caching, retries, focus refetch for REST | Redux Toolkit Query |
| Live updates | Server-Sent Events (native `EventSource`) | One-way, proxy-friendly, automatic reconnect | WebSocket: two-way not needed ([ADR-0023](../adr/0023-console-live-updates.md)) |
| Flow canvas | Hand-built SVG components | Fixed topology, full control of accessibility and motion | React Flow: built for editable graphs |
| Motion | CSS transitions; Motion for React only if needed after CT-3.2 | Small bundle | — |
| BFF | Node.js (active LTS line) + Fastify + TypeScript | Small memory footprint for the 2 GB demo host; same language as the web app | Spring Boot BFF ([ADR-0021](../adr/0021-console-spa-and-bff.md)) |
| Validation | zod | One schema for types and runtime checks | — |
| OAuth | openid-client | Maintained, certified OAuth/OIDC client with PKCE | Hand-written flow |
| JWT signing | jose | RS256 signing with a key from configuration | — |
| Tests | Vitest, Testing Library, Playwright, axe-core, MSW (web mocks), undici MockAgent (BFF) | Standard for the stack | Jest (the LWC project keeps Jest) |
| Lint and module rules | ESLint, Prettier, dependency-cruiser | Mirrors ArchUnit | — |

## 10. Error handling

| Situation | BFF behaviour | What the user sees |
|---|---|---|
| Upstream problem | Allow-listed code and masked detail only | Source and actionable message with correlation |
| Upstream 429 | Back off for `Retry-After`; observer stretches its intervals | "Hub rate limit: slowing updates" in the banner |
| Upstream unreachable / 5xx | Retry reads once; mark the source stale | The panel dims, "stale · hub unreachable" (CFR-19) |
| Org budget or governor unavailable | Deny affected calls, including checks when due | Show last confirmed allowance and retry guidance. Expired verification closes access. |
| Session expired | 401 on API, `session-expired` on the stream | Sign-in prompt keeping the focus |
| Bug in the BFF | 500 with a correlation ID, logged with stack | "Something went wrong" with the correlation ID to copy |

## 11. Configuration

| Variable | Meaning | Local | Demo |
|---|---|---|---|
| `CONSOLE_MODE` | `local` or `demo` | `local` | `demo` |
| `CONSOLE_LAB` | Lab controls on | `true` with the lab profile | must be `false` (start-up check) |
| `CONSOLE_PUBLIC_URL` | Base URL for OAuth callbacks | `http://localhost:8095/console` | `https://<host>/console` |
| `HUB_BASE_URL`, `ERP_BASE_URL` | Internal addresses | Compose service names | Host network addresses |
| `CONSOLE_ISSUER_KEY` | Dedicated signing key | Outside-repo test key | SSM SecureString |
| `ERP_API_KEY` | ERP key | `.env` | SSM SecureString (the existing parameter) |
| `SF_LOGIN_URL`, `SF_CLIENT_ID`, `SF_CLIENT_SECRET` | External Client App | `.env` | SSM |
| `SESSION_SECRET` | Cookie signing | `.env` | SSM SecureString |
| `GOVERNOR_PERMIT_URL` | Private CHG-10 service with dedicated audience and configured console issuer | Internal network only | Host-private listener only |
| `ORG_DAILY_CAP` | Hub-authoritative rolling console allowance, CHG-10 | 1000 | 1000 |
| `TOXIPROXY_URL` | Lab only | `http://toxiproxy:8474` | absent |
