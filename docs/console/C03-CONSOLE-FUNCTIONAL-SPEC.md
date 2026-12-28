# C03 · Console Functional Specification

**Status:** Proposed · v0.1.1 · 17 Dec 2026
**Owner role:** Product manager with the architect · **Source of truth for:** screens (SCR), console use cases (CUC), the failure simulator catalogue (SIM), guided scenarios (SCN), the demo timing preset and baseline reset
**Related:** [C02 requirements](C02-CONSOLE-REQUIREMENTS.md) · [C05 interfaces](C05-CONSOLE-INTERFACES.md) · [C07 UX](C07-CONSOLE-UX-AND-VISUAL-DESIGN.md) · [06 hub functional spec](../06-FUNCTIONAL-SPECIFICATION.md) · [demo script](../demo-script.md) · [ADR-0024](../adr/0024-console-failure-simulation-boundary.md)

## 1. The worked example

The console uses the hub's worked example data ([06 §1](../06-FUNCTIONAL-SPECIFICATION.md#1-worked-example-used-throughout)): the demo Account with a Pune shipping address linked to an ERP customer, products SKU-PUMP-100, SKU-VALVE-020 and SKU-SEAL-005 in the standard price book, and the ERP stock the mock ERP seeds. Every scenario below starts from the **baseline** of [§8](#8-baseline-and-reset).

## 2. Screens

After sign-in, `/console/` offers **Mock ERP**, **SyncBridge Hub** and **Playground**. A direct link goes straight to the requested authorised route. A compact application switcher also links Scenarios and Settings. Transactions belong to Hub with a stable SCR-04 alias. Salesforce links open the configured org separately. See [C07 §2](C07-CONSOLE-UX-AND-VISUAL-DESIGN.md#2-layout).

| ID | Screen | Route | Purpose | Roles | Requirements |
|---|---|---|---|---|---|
| SCR-01 | Sign-in | `/console/` without a session | Explains the console in one paragraph; "Sign in with Salesforce"; refusal page for missing permission sets | everyone | CFR-01 |
| SCR-02 | Playground | `/console/playground` | Three panels, failure simulator, live timeline, focused record | viewer (read), operator, admin | CFR-05–16, 18–28 |
| SCR-03 | Scenarios | `/console/scenarios`, `/console/scenarios/{scn}` | Catalogue and runner with compact guidance or a rail at wide sizes | operator, admin | CFR-30–33 |
| SCR-04 | Transactions | `/console/transactions`, `…/{correlationId}` | Resolve into Hub transactions, retaining approved filter and record IDs. Masked inspection by default. | all | CFR-17, 24, 27 |
| SCR-05 | Settings | `/console/settings` | Mode, lab state, timing preset values, budgets (ops-api, org), baseline reset, about (versions, commits) | all (reset: operator) | CFR-04, 34 |
| SCR-06 | Mock ERP | `/console/erp` | Warehouse home, customers, catalogue, inventory, orders, reservations and event history | all, writes by role | CFR-11, 12, 36 |
| SCR-07 | SyncBridge Hub | `/console/hub` | Operations home, worklists, investigation, recovery and experiments | all, writes by role | CFR-13–29, 36 |
| SCR-08 | Recorded proof | `/console/proofs/{proofSlug}` | A recorded run of a failure that is not triggered live, marked "Recorded · not live" | all | CFR-29 |
| SCR-09 | Error and offline | any | Upstream unreachable, session expired, org budget reached, with what still works | all | CFR-03, 19 |

### 2.1 Application map and task ownership

Every path below is relative to its own root. Each list has a named empty state, refresh, bounded search, filters, stable rows, data age and an explicit result scope. Detail opens by ID. Back restores the prior list, page and selection. Keep personal search terms and drafts in tab memory only. Deep links carry validated IDs and safe filter enums. Recheck access on reload, stale links and app switches.

| Mock ERP destination | Primary task and detail | Contract |
|---|---|---|
| `/` Today | Open confirmed work, stock exceptions and recent changes. Mark totals as page-scoped unless a complete bounded export was read. | CAPI-21, 22, 28 |
| `/customers` → `/{id}` | Find an external reference, inspect version, change shipping address and see related orders where linked | CAPI-20, 22, 24 |
| `/products` → `/{id}`, `/prices` | Inspect SKU, name, activity, currency and integer minor-unit prices. Edit one product or currency with before/after confirmation. | CAPI-21, 26, 27 |
| `/inventory` → `/{productId}` | Compare on hand, reserved and available. Validate adjustments against current holds. | CAPI-21, 25 |
| `/orders` → `/{id}` | Filter by external reference or status, inspect lines, total, reservation and fulfilment. Pick, ship or deliver an eligible order and read it back. | CAPI-22, 23 |
| `/reservations` → `/orders/{id}#reservation` | Inspect holds, release and consumption using selected order details. Show coverage of loaded orders. Avoid a request per list row. | CAPI-22 |
| `/events` → `/{id}` | Inspect recent outbound events by aggregate, version and publication state. Outside the returned window show “History unavailable”. | CAPI-28 |

Creation and confirmation belong to the upstream sales process and saga. Release and cancellation are visible outcomes of compensation before the S4 pivot. Do not add manual business-command buttons. Account creation opens native Lightning, with explicit refresh after return. The sales form uses existing Accounts.

| Hub destination | Primary task and detail | Contract |
|---|---|---|
| `/` Operations | Triage blocked work by age and status. Open a transaction by ID or move from a backlog to the relevant list. | CAPI-30, 34–39 |
| `/transactions` → `/{correlationId}`, `/records/{id}` | Follow one attempt or compare correlations on a record timeline. Open the matching ERP or Salesforce record when verified. | CAPI-31–33 |
| `/sagas` → `/{id}` | Find by business key, inspect steps and compensation, recover eligible failures | CAPI-34, 46 |
| `/queues`, `/inbox`, `/dlq` → `/{id}` on supported lists | Compare aggregate backlogs with inbox and dead-letter evidence. Select a message, inspect eligibility, retry, skip, replay or discard by role. | CAPI-30, 35, 39–41, 48 |
| `/conflicts` → `/{id}`, `/reconciliation` → `/{id}` | Compare base and edits, resolve, inspect run diffs and verify repairs | CAPI-36, 37, 43–45, 47 |
| `/flows`, `/governor` | Review paused flows, listener, lane pressure and permitted controls | CAPI-30, 38, 39, 42, 49 |
| `/experiments` | Review environment and scope, arm an eligible experiment, observe it and stop owned effects | CAPI-50–56 |

**First usable release.** Both complete information architectures, live read paths and primary workflows ship together. A warehouse user finds a confirmed order, ships it, reviews consumption and can also maintain prices, products, stock and customer addresses. A Hub operator independently finds the saga, inspects the record and can resync, resolve a conflict, review a diff or replay an eligible command. The operator sees the result in Hub. Neither task needs a Playground launch, a prior selection or a running scenario. Subsequent enhancements follow C10. Hide unavailable future actions and show permission or readiness reasons for existing ones.

## 3. Actions by panel

Each action is one allow-listed console API operation ([C05](C05-CONSOLE-INTERFACES.md)); none passes arbitrary paths or bodies upstream.

| Panel | Action | Role | Upstream effect | Console API |
|---|---|---|---|---|
| Salesforce | Create order (products, quantities) | operator | Opportunity + line items created in the org as the signed-in user | CAPI-14 |
| Salesforce | Mark Closed Won | operator | Stage updated; the org's trigger publishes `SB_Order_Submitted__e` | CAPI-15 |
| Salesforce | Edit shipping address | operator | Account updated; CDC event to the hub | CAPI-12 |
| Salesforce | Refresh | all | SOQL reads, counted on the org budget | CAPI-10, 11, 13, 16 |
| ERP | Pick / Ship / Deliver eligible order | operator | ERPADM-04 fulfilment with status event | CAPI-23 |
| ERP | Change customer address | operator | ERPADM-05; `CustomerAddressChanged` | CAPI-24 |
| ERP | Set stock | operator | ERPADM-07; no event | CAPI-25 |
| ERP | Change price / product | operator | ERPADM-10 / ERPADM-09; events | CAPI-26, 27 |
| Hub | Recovery actions with the applicable preview or local confirmation (C05 §4.4) | operator (discard requires admin) | API-07, 09, 10, 13, 14, 17, 18, 20, 26, 30, 31 | CAPI-40–48 |
| Hub | Resolve conflict | operator | API-23 | CAPI-43 |
| Hub | Change governor share | admin | API-35 | CAPI-49 |
| Simulator | Arm / disarm a control, preset | operator (SIM-14: admin) | [§5](#5-failure-simulator-catalogue) | CAPI-51, 52 |
| Settings | Baseline reset | operator | [§8](#8-baseline-and-reset) | CAPI-54 |

## 4. Use cases

Format: actor, trigger, main flow, what the console shows, alternative flows, postconditions. Hub behaviour is not re-specified here; links go to the hub use case.

### CUC-01 · Run an order end to end
- **Actor / trigger:** presenter; "Create order" on the demo Account.
- Create a draft with 2 × SKU-PUMP-100. Draft CDC may be SKIPPED. Verify no order saga before Closed Won. Win it, find the submission by Opportunity, and follow returned steps. Read back SYNCED, the ERP order number, CONFIRMED and a HELD reservation. Crossing into SHIPPED consumes the hold.
- **Shows:** saga stepper five steps SUCCEEDED; timeline with real times (the AWS run recorded 3.3 s from Closed Won to COMPLETED).
- If blocked, show only the observed pause, retry, circuit or error and any returned deadline.
- **Postconditions:** sync record linked; nothing armed. Hub use case: UC-01, UC-02.

### CUC-02 · Break the ERP and watch recovery
- Arm SIM-01 on an isolated target, win an order, inspect returned failures and remove the rule. Verify the same order completes or follow the selected dead letter. Show breaker changes only when sampled.
- Separate saga attempts, HTTP retries and queue deliveries. Only count facts returned at each layer.

### CUC-03 · Out of stock compensates
- **Main flow:** SIM-07 sets SKU-SEAL-005 to 6 → order 10 × SKU-SEAL-005 → S3 reservation answers `409 out-of-stock` → compensations C2 (cancel ERP order) and C0 (Salesforce FAILED with the shortage message) → Opportunity shows FAILED. Hub: UC-02 alternative, demo script §3.

### CUC-04 · Address both ways
- Salesforce edit → ERP customer updated, the ERP's echo recognised; ERP edit → Account updated, CDC echo not sent back. Hub: UC-07, UC-08.

### CUC-05 · Concurrent edits open a conflict
- SIM-10 submits both edits. Compare observed writes and any open case, including a possible intervening overwrite (FC-50). Choose a side only on a current case, verify convergence. A race without a case is inconclusive.

### CUC-06 · Silent drift found and repaired
- SIM-11 makes silent ERP edits (price and street) → reconciliation run → in-flight records skipped until the settle window passes → second run finds `FIELD_MISMATCH` diffs → ERP-owned price repaired automatically and verified; the two-way address follows the detected policy. Hub: UC-13.

### CUC-07 · Pause and resume
- Pause `erp-dispatch` → change an address → command published but not delivered → resume → delivered once. Hub: UC-12.

### CUC-08 · Retry exhaustion and replay
- SIM-13 → address edit → select the matching valid ERP command in the DLQ → disarm → preview and replay with reason → verify its state and ERP effect. ALR-01 is a related alarm reference only.

### CUC-09 · Lost response after commit
- SIM-06 targets creation once. Verify one order for that Opportunity and eventual completion. FC-33 explains key reuse. Show an HTTP retry or stored response only with direct evidence.

### CUC-10 · Duplicate and out-of-order ERP events
- Redeliver a known event, compare IDs and final status. Distinguish deduplication from a separate older, unseen version in a controlled proof.

### CUC-11 · API quota pressure
- Review the LIVE, REPAIR and BACKFILL lanes. In an exclusive environment lower the share, observe actual waits or continued service and restore the prior share. See SCN-12.

### CUC-12 · Inspect any transaction
- In Hub, select an ID, inspect the permitted trace and open the related record history (API-36). Viewer data is masked throughout.

### CUC-13 · Reset to baseline
- Settings → review owned changes → stop or restore eligible effects → verify each result. Unresolved effects remain visible with reasons and links. History stays.

## 5. Failure simulator catalogue

Three tiers ([ADR-0024](../adr/0024-console-failure-simulation-boundary.md)):

- **Live** uses an existing mechanism. Availability also requires the right role, dedicated synthetic targets and verified cleanup. Shared environments may offer a smaller subset.
- **Lab**: a network fault injected by Toxiproxy in local Compose (CHG-08). Local mode only; the code path does not exist in the demo image's configuration.
- **Recorded**: not triggered from a UI. Shows the proving test and a recorded run, marked "Recorded · not live".

Temporary faults require enforceable expiry (default 5 minutes proposed). A one-time business edit has a lasting effect and a separate recovery step. Always show scope and persistence before confirmation.

### 5.1 Catalogue

| ID | Control | Tier | Mechanism (existing unless marked) | Parameters | What the hub does | Watch on screen | Disarm |
|---|---|---|---|---|---|---|---|
| SIM-01 | ERP unavailable | Live | ERPADM-01 `HTTP_503` on approved paths in a dedicated ERP | TTL | Retry and possibly open the circuit (window 20, minimum 10 calls at defaults) | Returned breaker samples and backlog | CHG-04 owned ID or native expiry |
| SIM-02 | HTTP 500 | Live | `HTTP_500` on a chosen endpoint | endpoint, probability, count, TTL | Retryable classification, retries, DLQ after the receive count | Attempts per step | same |
| SIM-03 | Throttled (429) | Live | `HTTP_429` | endpoint, probability, count, TTL | Treated as retryable with backoff | Attempts, delays | same |
| SIM-04 | Response timeout | Live | `TIMEOUT` (connection held past the 5 s read limit) | endpoint, probability, count, TTL | Time limiter, retry with the same key | Attempt durations | same |
| SIM-05 | Slow ERP | Live | `DELAY` | delay 100–20,000 ms, probability, TTL | Slow calls count toward the breaker (3 s slow-call threshold) | Step durations; breaker may open | same |
| SIM-06 | Lost response after commit | Live | `COMMIT_THEN_DROP` | order create, reserve or confirm, count 1, TTL | Retry may succeed in the same saga attempt | One matching effect and any observed retry evidence | same |
| SIM-07 | Insufficient inventory | Live | ERPADM-07 on dedicated SKU | on hand ≥ reserved | Shortage before pivot triggers compensation | C2, C0 and FAILED | Verify pre-state and holds before restoration |
| SIM-08 | Duplicate ERP events | Live | ERPADM-06 redelivery | event, copies 1–5 | Same event ID, different transport dedup IDs | Show available receipt evidence and unchanged final record | No recall, verify outcome |
| SIM-09 | Late redelivery | Live | ERPADM-06 `outOfOrder: true` after a newer event | event | A seen ID can deduplicate first | Compare status, use isolated FC-09 proof for stale version | No recall |
| SIM-10 | Concurrent address edits | Live | Org PATCH and ERPADM-05 together | two synthetic streets | Conflict detection depends on timing | Compare actual values and case | Resolve if open, verify both sides |
| SIM-11 | Silent drift | Live | ERPADM-08 silent edit on dedicated record | supported entity and value | Eligible for comparison after settling | Diffs and verified repairs | Repair or resolve and verify. Dismissal leaves drift. |
| SIM-12 | Pause processing | Live | API-20, exclusive lab | flow, version, reason | Flow stops at its boundary | PAUSED, backlog | Versioned resume for owned pause only |
| SIM-13 | Valid command exhausts retries | Live | `HTTP_500` on one dedicated ERP endpoint | endpoint, TTL | DLQ if budget exhausted before expiry | Selected command and observed history | Delete owned rule, then eligible replay |
| SIM-14 | API quota pressure | Live (admin) | API-35, exclusive lab | share 5–50 % | Refill policy changes | Real lane states and waits if any | Versioned restore of original share |
| SIM-15 | SQS unreachable | Lab | Toxiproxy cut between hub and ElasticMQ (new, CHG-08) | latency or cut, TTL | Relay send failures, backoff, resume; nothing lost (TS-113) | Outbox pending rising then draining | remove toxic |
| SIM-16 | Database unreachable | Lab | Toxiproxy cut between hub and PostgreSQL (CHG-08) | latency or cut, TTL | Loops back off, readiness DOWN, recovery (TS-114) | Hub panel "stale · hub unreachable", then recovery | remove toxic |
| SIM-17 | ERP network partition | Lab | Toxiproxy cut between hub and mock ERP (CHG-08) | latency or cut, TTL | Connect timeouts (2 s), breaker | as SIM-01, with connection errors | remove toxic |
| SIM-18 | Hub crash mid-saga | Recorded | Crash suite TS-101 (SIGKILL at S1–S5, C3, C2) | — | Resumes from the last committed step | Recorded timeline | — |
| SIM-19 | Salesforce duplicate or out-of-order delivery | Recorded | Pub/Sub redelivery cannot be forced in a real org; inbox dedup tests | — | Dedup by replay ID and event UUID; head-of-key order | Recorded timeline | — |
| SIM-20 | Replay ID expired | Recorded | TS-111 (FC-11): listener opens a backfill and resubscribes | — | Backfill run over the gap | Recorded timeline | — |
| SIM-21 | Org API limit reached | Recorded | Governor `LIMIT_PAUSED` tests (TS-115–TS-117) | — | Pauses Salesforce calls, probes, resumes | Recorded governor chart | — |

### 5.2 Coverage of the requested failures

| Requested in the brief | Control | Tier |
|---|---|---|
| ERP unavailable | SIM-01 (and SIM-17 in local) | Live (Lab) |
| HTTP 500 / 503 | SIM-02, SIM-01 | Live |
| Response timeout | SIM-04 | Live |
| Slow ERP response | SIM-05 | Live |
| Insufficient inventory | SIM-07 | Live |
| Duplicate events | SIM-08 (ERP side); SIM-19 (Salesforce side) | Live; Recorded |
| Out-of-order events | SIM-09 late delivery, separate stale-version proof, SIM-19 Salesforce | Live redelivery, isolated or recorded decision |
| Lost response after successful commit | SIM-06 | Live |
| Concurrent address updates | SIM-10 | Live |
| Silent data drift | SIM-11 | Live |
| Pause and resume processing | SIM-12 | Live |
| Dead-letter queue and replay | SIM-13 + CFR-27 | Live |

**Additional failure coverage.** These are variations and limits of the catalogue, with no extra live injection routes. A proof requires a scrubbed recording with a test and commit. Without one, show “Evidence pending” and disable playback.

| Requested behaviour | Safe demonstration and boundary |
|---|---|
| Missing mapping or invalid order | Show real form validation separately. For server rejection use a prepared, isolated negative fixture or a recorded failure. Never alter mappings or send arbitrary payloads from the browser. |
| Salesforce validation error | Show an isolated per-record rejection and the other results in the batch (FC-16). No validation-rule changes to the org. |
| Cancellation and partial success | SCN-03 shows the pending order cancelled after failed reservation. Any other cancellation policy needs separate backend support. |
| Duplicate command, interruption or delay | SCN-10 shows the business effect. Require FC-33 evidence for actual key reuse. Use SCN-05 for a pause and SIM-18 for interrupted saga execution. |
| Missing event or unreported drift | SCN-08 demonstrates field drift. Separate FC-30 evidence demonstrates a missing saga. |
| Malformed poison message and queue accumulation | Show FC-23 / TS-123 separately from SCN-06. Inspect eligible and ineligible items in an isolated worklist. Never flood the shared queue. |
| Actual exhausted org allocation | SIM-21 recorded only. SCN-12 changes a share without exhausting the org. |

No new Hub fault injection endpoint is proposed.

### 5.3 Ownership of fault rules

The console never calls ERPADM-03. Individual disarm requires CHG-04. Remember rule ID, owner, run, original absolute expiry, scope and expected parameters. Check against ERPADM-02 and delete only that owned ID. Vanished or expired means already stopped. A mismatch, restart or lost creation response means unverified. Keep it visible, wait for the ERP expiry and never re-create survivors.

Only one mutating run or experiment may hold the dedicated environment at once, across sessions. Block conflicting manual controls. Require a fresh readiness scan after restart and refuse a new run while ownership or cleanup is uncertain. Shared environments cannot inject global faults. Temporary effects without native TTL (pauses, share changes and toxics) require an exclusive disposable local stack with independently enforced teardown. Disable them when that guarantee is absent, including AWS. One-shot edits and redeliveries never promise automatic reversal.

### 5.4 Presets

| Preset | Controls | Purpose |
|---|---|---|
| Flaky ERP | SIM-02 probability 0.3 on order create + SIM-05 1,500 ms probability 0.5 | Retries that succeed |
| ERP down | SIM-01 | Circuit breaker |
| Black Friday | SIM-07 SKU-PUMP-100 on-hand 6 | Compensation |
| Lost in the post | SIM-06 on order create, count 1 | Idempotency |
| Busy org | SIM-14 share 10 % | Governor lanes |

## 6. Guided scenarios

Each run starts with role, fixture, budget, mode, cleanup and capability checks. Show story, difficulty, prerequisites and expected result before Start. Each step has an action, checkpoint, deadline, observed data and “why” links. Missing evidence yields waiting, inconclusive or blocked. Pause, step and speed change the presentation only. A timeout never passes a checkpoint. Verify, show remaining effects and offer Stop or Run again with fresh IDs. Recorded substeps are independently labelled and cannot satisfy live gates.

| ID | Scenario | From | Steps (action → checkpoint) | Proves | Time *(proposed)* | Role |
|---|---|---|---|---|---|---|
| SCN-01 | A won deal becomes an ERP order | Demo script §1 | Draft exists, zero order sagas → Closed Won → submitted event and successful saga → SYNCED with ERP number, CONFIRMED and HELD | Inbox, saga, outbox, write-back | 1 min | operator |
| SCN-02 | The ERP ships the order | §2 | Start with SCN-01 order → Pick or Ship as eligible → SHIPPED, reservation CONSUMED, event and matching Opportunity status | ERP → Salesforce | 1 min | operator |
| SCN-03 | Out of stock compensates | §3 | SIM-07 → stock 6; order 10 × SEAL, Closed Won → reservation rejected → C2 and C0 succeed → ERP CANCELLED, saga COMPENSATED, Opportunity FAILED with shortage | Compensation before the pivot | 1.5 min | operator |
| SCN-04 | The address both ways | §4 | Salesforce edit → ERP customer address equals it; ERP edit → Account equals it. Use observed echo disposition or separate test proof. | Bidirectional sync, echo hashes | 2 min | operator |
| SCN-05 | Pause and resume | §5 | pause `erp-dispatch` → flow PAUSED; address edit → command published, ERP unchanged; resume → verify matching ERP state | Kill switches | 2 min | operator |
| SCN-06 | Retry exhaustion, DLQ, replay | §6 | SIM-13 → address edit → selected parseable ERP command dead-lettered → disarm → replay → item REPLAYED with original command ID, verify address | DLQ and replay | 3 min with preset | operator |
| SCN-07 | Both sides edit at once | §7 | SIM-10 → inspect observed changes and OPEN case if created → Take Salesforce → verify both values and Account status. Report no case as inconclusive. | Conflict policies | 2 min | operator |
| SCN-08 | Silent drift found and repaired | §8 | SIM-11 on dedicated price and address → reconcile after settling → identify targeted diffs independently of unrelated rows → verify price repair and address resolution. Inspect skips and recheck pending work. | Reconciliation, FR-45 verification | 3 min with the preset (15 min without) | operator |
| SCN-09 | ERP outage | new | SIM-01 → order → observe failures → disarm → verify completion and one order. Require OPEN and CLOSED samples to claim breaker recovery. HALF_OPEN can fall between polls. | Resilience | 3 min | operator |
| SCN-10 | Lost response after commit | new | SIM-06 once on creation → verify rule hit if observable, saga completes, one matching order. Missing fault evidence means recovery unproven. | FC-33 | 1.5 min | operator |
| SCN-11 | Duplicate and late ERP events | new | Ship → SIM-08 → Deliver → SIM-09 on prior SHIPPED ID → verify DELIVERED remains. Use a distinct unseen older version in an isolated fixture or recorded TS-109 for STALE. | Dedup and FC-09 separately | 2 min | operator |
| SCN-12 | Quota pressure | new | SIM-14 → inspect actual lane states → compare a bounded pair of resync requests → restore previous share. FC-53 joins only a still-waiting fetch. Show separate work after claim. | Governor, conditional coalescing | 3 min | admin |

Scenario definitions live as data (`console/scenarios/*.yaml`), reviewed like code; the runner and the content lint (CTS-028) read them.

## 7. Demo timing preset

Some recoveries take long by design: the default ERP command retry delays (`syncbridge.erp.commands.retry-delays` 30 s, 2 m, 10 m, 30 m) can make live retry exhaustion impractical, and the reconciliation settle window (`syncbridge.recon.settle`) is 15 minutes. The demo on AWS shortened the retry delays with an SSM value for the day (demo script §6).

| Setting | Default | Preset *(proposed)* | Effect on scenarios |
|---|---|---|---|
| `syncbridge.erp.commands.retry-delays` | 30s, 2m, 10m, 30m | 5s, 5s, 5s, 5s | Shorter waits in SCN-06. Verify the actual DLQ item. |
| `syncbridge.erp.events.retry-delays` | 30s, 2m, 10m, 30m | 5s, 5s, 5s, 5s | Faster recovery of ERP events |
| `syncbridge.recon.settle` | 15m | 1m | Shorter settling in SCN-08. Verify diffs after the window. |

The preset is hub configuration, set at start (local: a Compose override file; demo: SSM values plus a hub restart). The console never changes it at run time; it reads the values the hub reports and shows them in the banner (CFR-04). Reading them needs one small addition (CHG-02). Exposing timing through the ops-api for writing was considered and rejected: it would be a run-time control over delivery behaviour that the hub's design does not have.

## 8. Baseline and reset

**Prepare.** Scope the run to allow-listed Northwind Traders records. Read and display starting values, versions, holds, flow states, share, rules, timing, queues and open cases. Reuse a verified linked Account, choose an eligible SKU or create a fresh draft through the sales form. Reject uncertain ownership, stale reads and contested fixtures. For SCN-03 require six available units on an isolated SKU with zero holds. Prefer selecting existing stock to changing it.

**Stop my experiment** ends guidance and disarms only verified, owned controls. **Reset this dedicated lab** previews a per-item plan restricted to the active run. Compare the recorded pre-state and expected post-write value/version to a fresh read. Restore only when exclusive ownership and safe preconditions hold. Preserve external pauses, rules, price edits, changed governor settings and concurrent business changes. Never reduce on-hand below current reservations. A missing guard, missing admin role, ambiguous outcome or changed version blocks that item. Never guess values from seed data.

Confirm once, recheck, execute permitted steps through C05 and verify each read-back. Show restored, already clear, skipped and needs-review rows with links. Keep orders, audit, unresolved cases and DLQ history. A partial reset stays partial. After restart, native expiry and independent lab teardown remain in force. Unattributed changes require operator review before another run.
