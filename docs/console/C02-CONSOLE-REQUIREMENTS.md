# C02 · Console Requirements

**Status:** Proposed · v0.1.1 · 17 Dec 2026
**Owner role:** Technical product manager · **Source of truth for:** console functional requirements (CFR) and non-functional requirements (CNFR)
**Related:** [C01 overview](C01-CONSOLE-OVERVIEW.md) · [C03 functional spec](C03-CONSOLE-FUNCTIONAL-SPEC.md) · [C08 testing](C08-CONSOLE-TESTING.md) · [05 hub requirements](../05-PRODUCT-REQUIREMENTS.md)

## 1. How to read this document

Format per requirement, as in [05 §4](../05-PRODUCT-REQUIREMENTS.md#4-functional-requirements): **ID · Name** · priority, then Objective; Actor and trigger; Preconditions; Behaviour; Postconditions; Acceptance criteria (AC); Dependencies. Priority: **M** must (console v1), **S** should, **C** could. The phase (P1–P6) is the owner's development order. Tests are in [C08 §4](C08-CONSOLE-TESTING.md#4-test-catalogue); the trace from requirement to screen, endpoint, test and task is in [§4](#4-traceability).

## 2. Functional requirements

### Area A · Access and session (CS1)

**CFR-01 · Sign in with Salesforce** · M
- Objective: only people the org trusts can act through the console, without a new user store.
- Actor/trigger: a person opens any console page without a session.
- Preconditions: External Client App `SyncBridge_Console` deployed (CHG-05); the user holds one of the `SyncBridge_Monitor_*` permission sets.
- Behaviour: OAuth web server flow with PKCE, `openid api`, verified identity and governed role lookup (C06 §2).
- Postconditions: an `HttpOnly`, `Secure`, `SameSite=Strict` session cookie; no Salesforce token reaches the browser.
- AC: direct entry returns to the requested safe route, unauthorised users get no session, and no upstream token enters the browser.
- Dependencies: ADR-0022, CHG-01, CHG-05, CHG-06, CHG-10.

**CFR-02 · Capabilities follow the role** · M
- Objective: the console never offers what the hub would refuse.
- Behaviour: enforce role and resource access server-side. Viewer reads are masked across all sources and exports. Operators perform permitted business, simulation and recovery actions. Only admins discard or change share. Field policy edits are excluded.
- AC: (1) a viewer sees no enabled action button; (2) a forged action request from a viewer session gets 403 from the BFF before any upstream call (CTS-031).
- Dependencies: [05 §3.3](../05-PRODUCT-REQUIREMENTS.md#3-actors-roles-and-permissions), CFR-01.

**CFR-03 · Sign out and session expiry** · M
- Behaviour: sign-out ends the BFF session and revokes the Salesforce token. Sessions end after 30 minutes idle or 8 hours total *(proposed)*. An expired session on the live stream gets a `session-expired` event and the page shows a sign-in prompt without losing the focused record.
- AC: (1) after sign-out, the old cookie gets 401; (2) the stream closes within 10 s of expiry.

**CFR-04 · Mode banner** · M
- Objective: no viewer mistakes a demo setting for production behaviour.
- Behaviour: the header shows the mode (`local`/`demo`), whether lab controls are on, whether the demo timing preset is on (with the values in a tooltip), any armed failure control, and the observer's data age.
- AC: render changes within 5 s of receipt, with a timestamp and unknown state for missing sources (CTS-012).

### Area B · ERP application, sales panel and Playground (CS1–CS2)

**CFR-05 · Three-panel playground** · M
- Behaviour: SCR-02 shows the Salesforce panel, the hub panel and the ERP panel side by side, with the failure simulator and the timeline below (layout in [C07 §2](C07-CONSOLE-UX-AND-VISUAL-DESIGN.md#2-layout)). Panels can be collapsed; the hub panel never is while a transaction is focused.
- AC: (1) at 1440×900 all five regions are visible without scrolling; (2) at 1280×720 the timeline collapses to a strip.

**CFR-06 · Record focus** · M
- Objective: all three panels talk about the same thing.
- Behaviour: focus is per tab. Resolve linked records via API-05/06, then timestamped API-36 entries. Preserve a selected correlation. For a new win use the Opportunity reference and API-11 business key. Never guess a join.
- AC: (1) focusing an ERP order highlights its Opportunity and Account; (2) a record with no sync record says "not synced yet" rather than an empty panel.

**CFR-07 · Salesforce panel data** · M
- Behaviour: lists Accounts (name, shipping address, `SB_Sync_Status__c`, ERP customer ID), Opportunities (stage, amount, `SB_Sync_Status__c`, ERP order number, ERP order status, last synced) and the standard price book's products. Data is read from the org on load, after each console action, and at most every 30 s while visible *(proposed)*.
- AC: (1) the sync status shown equals the org's field (CTS-010); (2) each refresh is counted on the org budget meter (CNFR-05).

**CFR-08 · Create an order** · M
- Actor/trigger: operator, "Create order" on an Account.
- Behaviour: a form for products and quantities from the standard price book; the BFF creates the Opportunity and its line items in one composite request as the signed-in user. Quantities are bounded 1–100. A unique name `Console <date> <n>` keeps runs apart.
- AC: the draft and lines exist with no order saga or ERP create command before Closed Won. CDC may already be present and SKIPPED ([first order evidence](../evidence/S7-first-order-aws-20261217.md)).

**CFR-09 · Mark Closed Won** · M
- Behaviour: sets the stage to Closed Won as the signed-in user; the org's own trigger publishes `SB_Order_Submitted__e`; the console then focuses the transaction.
- AC: the hub panel shows the inbox receipt of that event (CTS-040, org run).

**CFR-10 · Edit an Account's shipping address** · M
- Behaviour: inline edit of street, city, state code, postal code, country code; saved as the signed-in user.
- AC: the change reaches the ERP customer (SCN-04 checkpoint).

**CFR-11 · ERP panel data** · M
- Behaviour: customers (ID, external ref, address, version), products and prices, stock (on hand, reserved), sales orders (status, lines, total) with their reservations, and the ERP's recent outgoing events. Read through the ERP's export endpoints and two new read endpoints (CHG-03, CHG-04).
- AC: detail shows HELD at confirmation and CONSUMED on crossing SHIPPED. Browser traffic stays on the BFF (CTS-032).

**CFR-12 · ERP actions** · M
- Behaviour: pick, ship, deliver, update address, adjust stock, edit price, rename or change product activity through CAPI-23–27.
- AC: verify the ERP result, then applicable downstream events. Stock has no outbound event. Never infer Salesforce completion from an ERP response.

### Area C · Hub investigation and live transaction visualisation (CS1, CS3)

**CFR-13 · Flow canvas** · M
- Behaviour: the hub panel draws the path Platform Event/CDC → Inbox → Saga → Outbox → SQS → ERP adapter → ERP, and ERP events → Inbox → Salesforce writer → org. Each node shows a count or state from hub data ([C04 §7](C04-CONSOLE-ARCHITECTURE.md#7-data-bindings-what-each-visual-is-drawn-from)); the focused transaction's token moves along the path only when the hub reports the matching record.
- AC: (1) no node changes state without a matching upstream field (CTS-020); (2) a state the console cannot read is drawn grey and labelled "unknown", never guessed.

**CFR-14 · Saga stepper** · M
- Behaviour: the five steps (S1 ensure customer … S5 write back) and the compensations (C3, C2, C0) with status, attempt, command ID and timestamps from API-12; the pivot step is marked.
- AC: a compensated saga shows the compensations in the order the hub ran them (SCN-03).

**CFR-15 · Message movement** · M
- Behaviour: show returned API-01 counters with scope, approximation and age. Animate only correlated transitions under C04 §7.
- AC: values match API-01 at the same observer tick (CTS-021).

**CFR-16 · Live transaction timeline** · M
- Behaviour: the focused correlation's entries from API-33 (inbox events, saga steps, published messages, ERP outcomes, failures, DLQ messages, Salesforce writes, audit events), newest last, with real timestamps, icons for success (✓), failure (✗), retry (↻), compensation (↶) and duplicate (≡).
- AC: entry order equals the hub's order; times are the hub's, shown in the viewer's time zone with UTC on hover.

**CFR-17 · Transaction inspector** · M
- Behaviour: open correlation or record history, inspect evidence, source times and available error classifications. Guard payloads and exports by role.
- AC: returned fields retain their meaning. The viewer never receives unmasked values or an upstream body bypass (CTS-022).

**CFR-18 · Health strip** · M
- Behaviour: listener, circuit when reported, governor lanes LIVE, REPAIR, BACKFILL, flows, DLQ and latest reconciliation, each with freshness.
- AC: render sampled changes and label missing or skipped intermediate states unknown.

**CFR-19 · Data age** · M
- Behaviour: show age per source. Flag a missed refresh, failed request or reconnect, using a 10 s stale threshold for five-second status and two expected intervals for rotating detail. Label on-demand snapshots with read time.
- AC: stopping the hub makes the hub panel say "stale · hub unreachable" within 15 s (CTS-013).

### Area D · Recovery and failure simulation (CS1, CS4)

**CFR-20 · Simulator catalogue** · M
- Behaviour: the failure simulator lists the controls of [C03 §5](C03-CONSOLE-FUNCTIONAL-SPEC.md#5-failure-simulator-catalogue), grouped as Live, Lab and Recorded, each with what it does, the mechanism it uses, and what to watch.
- AC: a control unavailable in the current mode or role is shown disabled with the reason.

**CFR-21 · Arm and disarm with parameters** · M
- Behaviour: bound probability 0–1, delay 100–20,000 ms, count 1–50 and supported TTL 30 s–30 min. Enforce C03 §5.3 ownership, expiry and environment gates. Explain persistent edits before execution.
- AC: one intended effect, independent expiry for temporary faults, no automatic repeats or silent renewal (CTS-024–026).

**CFR-22 · Presets** · S
- Behaviour: named combinations, e.g. "Flaky ERP" (HTTP_500 probability 0.3 + DELAY 1,500 ms), "ERP down" (HTTP_503 probability 1), "Black Friday stock" (stock to 6 on SKU-PUMP-100).
- AC: review each effect. Stop and report partial success if a step fails. Clean up only verified owned changes.

**CFR-23 · Active faults panel** · M
- Behaviour: lists every armed control with time left, built from the systems themselves (ERPADM-02 rules, API-19 flows, lab toxics), so a fault armed outside the console also shows, labelled "external".
- AC: a fault rule created with the ERP admin API directly appears within one tick (CTS-026).

**CFR-24 · Recovery actions with safe confirmation** · M
- Behaviour: use the operation matrix in C05 §4.4 for every Hub recovery, including guided actions. Show real effects and risk where supported. Otherwise label the local review explicitly. Require a reason and applicable version.
- AC: opening or cancelling performs zero upstream mutations. Stale confirmations require fresh review. Audit records the correct actor (CTS-034, 044).

**CFR-25 · Conflict side by side** · M
- Behaviour: a conflict case shows base, Salesforce and ERP values in three columns with the differing fields highlighted, the policy applied and the times of both edits; Take Salesforce, Take ERP and Custom call API-23.
- AC: after a choice, both panels show the chosen value once written (SCN-07).

**CFR-26 · Drift comparison and repair** · M
- Behaviour: reconciliation runs with their diffs (type, field, Salesforce value, ERP value, repair action, status); in-flight skips are explained; repair and dismiss through CFR-24.
- AC: SCN-08 end state: price repaired and verified, address diff resolved through a conflict.

**CFR-27 · DLQ inspection and replay** · M
- Behaviour: show permitted message evidence and original command ID. Replay only a parseable, eligible ERP command with the original ID.
- AC: verify the selected item and related effect independently. Malformed messages and ERP events have no replay action.

**CFR-28 · Lab controls** · S
- Behaviour: in `local` mode only, network cuts between the hub and SQS, PostgreSQL or the ERP through Toxiproxy (CHG-08), with latency or a full cut.
- AC: (1) the controls do not exist in `demo` mode, not merely hidden (CTS-033); (2) a cut to SQS shows the relay backing off and recovering (SCN lab variant).

**CFR-29 · Recorded proofs** · M
- Objective: failures that cannot be triggered safely still have something to show.
- Behaviour: each Recorded control opens the failure case, the test that proves it, and a recorded timeline from a local run, every screen marked "Recorded · not live" with the recording's date and commit.
- AC: no recorded item is drawn on the live canvas.

### Area E · Guided scenarios (CS5)

**CFR-30 · Scenario catalogue** · M
- Behaviour: SCR-03 lists the scenarios of [C03 §6](C03-CONSOLE-FUNCTIONAL-SPEC.md#6-guided-scenarios) with duration, role needed, mode and what it proves.

**CFR-31 · Step runner with real checkpoints** · M
- Behaviour: a scenario runs as steps; each step does one action (or asks the presenter to) and then waits for a checkpoint, a condition on real data (e.g. saga `COMPLETED` from API-12) with a timeout. A missed checkpoint stops the run and shows what the system did instead.
- AC: (1) a checkpoint never passes on a timer alone (CTS-027); (2) a timeout shows the last observed state.

**CFR-32 · Explanations** · M
- Behaviour: each step has a short "what happens" and a "why it works" with links to the mechanism, the FC row, the ADR and the code path.
- AC: every scenario step has both texts and at least one link (CTS-028, content lint).

**CFR-33 · Scenario timing** · S
- Behaviour: scenarios that wait on retries or the reconciliation settle window state the wait and use the demo timing preset when it is on ([C03 §7](C03-CONSOLE-FUNCTIONAL-SPEC.md#7-demo-timing-preset)); otherwise they offer to continue later.

### Area F · Application foundations, reset and presentation (CS1 onwards)

**CFR-34 · Baseline reset** · M
- Behaviour: separate stopping owned effects from previewed restoration on a dedicated lab. Apply C03 §8 guards before any experiment.
- AC: unrelated changes survive. Show remaining effects, including unknown ownership after restart. Block unsafe repeats (CTS-029).

**CFR-35 · Presentation mode** · S
- Behaviour: larger type, the focused transaction only, keyboard shortcuts for the next scenario step, and a paced playback toggle ([C07 §5](C07-CONSOLE-UX-AND-VISUAL-DESIGN.md#5-motion-rules)).

**CFR-36 · Independent Mock ERP and SyncBridge Hub applications** · M
- Behaviour: both applications own a direct root, navigation, worklists, details, forms, empty and error states, responsive focus and deep links from CM1. See C03 §2.1 and C07 §2.
- AC: sign in to a bookmarked order and complete shipment. Independently locate a record in Hub, inspect its history and verify an eligible resync. Reload and use Back without visiting Playground. No hidden sibling loads. A sibling failure is local while shared authorisation remains valid (CTS-047–049).

**CFR-37 · Run summary export** · C
- Behaviour: export a finished scenario run as Markdown (steps, checkpoints, times, correlation IDs), for an evidence file.

## 3. Non-functional requirements

| ID | Category | Requirement | Target and status |
|---|---|---|---|
| CNFR-01 | Honesty | Every live visual state is derived from an upstream field named in [C04 §7](C04-CONSOLE-ARCHITECTURE.md#7-data-bindings-what-each-visual-is-drawn-from); recorded or simulated content is labelled | 100 %, mandatory; CTS-020–023 |
| CNFR-02 | Live latency | One active focus at full cadence, from a fact becoming queryable in API-33 to the live store. Measure rendering delay separately. | p95 ≤ 3 s *(proposed)*, exclude detail rotation and paced presentation |
| CNFR-03 | Page performance | First load of each application and Playground on a 50 Mbit/s link | LCP ≤ 2.5 s and initial JS ≤ 350 KB gzip per entry *(proposed)* |
| CNFR-04 | ops-api budget | The observer stays inside the hub's limit of 60 reads a minute per principal ([11 §2.7](../11-API-SPECIFICATION.md#27-rate-limits)) | ≤ 55 reads/min, whatever the number of browsers; mandatory |
| CNFR-05 | Org budget | Every delegated data call, including role checks, passes the governor and additional console cap. Surface remaining allowance and next check. | 1,000 calls per rolling day *(proposed)*, fail closed on unknown |
| CNFR-06 | Security | No ERP admin endpoint, ERP API key, console signing key or Salesforce token reaches a browser; CSP without `unsafe-inline` scripts | Mandatory; CTS-030–033, ZAP baseline 0 FAIL |
| CNFR-07 | Least change | Existing systems change only as listed in [C05 §6](C05-CONSOLE-INTERFACES.md#6-changes-to-existing-systems) | Mandatory; hub `./mvnw verify` and ArchUnit green |
| CNFR-08 | Accessibility | WCAG 2.2 AA; every animation has a text equivalent; `prefers-reduced-motion` honoured | axe 0 serious or critical; keyboard path through SCN-01 |
| CNFR-09 | Browsers | Current and previous major of Chrome, Edge, Firefox and Safari on desktop; minimum 1280×720 | Playwright on Chromium, Firefox and WebKit |
| CNFR-10 | Reliability | BFF restart invalidates sessions, runs and ownership. Reconcile upstream facts without renewing expiry or replaying writes. | CTS-026, 029, 053 |
| CNFR-11 | Footprint | The console container fits the demo host | ≤ 192 MB memory limit *(proposed; measured in CT-6.4, COQ-07)* |
| CNFR-12 | Cost | AWS cost added by the console | ≤ US$0.10 a day on the current instance *(proposed estimate)*, or the instance upgrade the owner approves |
| CNFR-13 | Maintainability | TypeScript strict; module rules enforced in CI (dependency-cruiser), as ArchUnit does for the hub | Mandatory |
| CNFR-14 | Testability | Console CI runs without an org or AWS; org-dependent scenarios run as recorded manual checks | Mandatory |
| CNFR-15 | Observability | Every BFF request and upstream call carries a correlation ID, the hub's when one exists; structured JSON logs | Mandatory |
| CNFR-16 | Local development | One command starts the console with the local stack; hot reload for the web app | Mandatory |

## 4. Traceability

| Requirement | Screens | Console API | Components | Tests | Task |
|---|---|---|---|---|---|
| CFR-01–03 | SCR-01 | CAPI-01–04 | CCMP-10, CCMP-11 | CTS-001–003, CTS-030 | CT-1.4 |
| CFR-04 | all | CAPI-01, CEVT-01 | CCMP-01, CCMP-14 | CTS-012 | CT-3.1 |
| CFR-05, 06 | SCR-02 | CAPI-32 | CCMP-02, CCMP-09 | CTS-014 | CT-2.1, CT-2.2 |
| CFR-07–10 | SCR-02 | CAPI-10–17 | CCMP-03, CCMP-11 | CTS-010, CTS-040–042 | CT-2.3, CT-2.4 |
| CFR-11, 12 | SCR-02, SCR-06 | CAPI-20–28 | CCMP-04, CCMP-13 | CTS-011, CTS-032 | CT-1.7, CT-2.5, CT-2.6 |
| CFR-13–16 | SCR-02, SCR-07 | CAPI-05, 06, 30–34, 39, CEVT-01–05 | CCMP-05, CCMP-06, CCMP-14 | CTS-020, CTS-021 | CT-1.8, CT-3.2–CT-3.5 |
| CFR-17 | SCR-04, 07 | CAPI-31, 33 | CCMP-06 | CTS-022 | CT-1.8, CT-3.6 |
| CFR-18, 19 | all | CEVT-01, CEVT-10 | CCMP-05, CCMP-09 | CTS-013 | CT-1.8, CT-3.3 |
| CFR-20–23 | SCR-02, 07 | CAPI-50–53 | CCMP-07, CCMP-15 | CTS-024–026 | CT-4.1–CT-4.3 |
| CFR-24–27 | SCR-02, 04, 07 | CAPI-40–49 | CCMP-06, CCMP-12 | CTS-034, CTS-043–045 | CT-1.8, CT-4.4, CT-4.5 |
| CFR-28 | SCR-02, 07 | CAPI-55–56 | CCMP-17 | CTS-033 | CT-4.6 |
| CFR-29 | SCR-08 | CAPI-70 | CCMP-18 | CTS-023 | CT-4.7 |
| CFR-30–33 | SCR-03 | CAPI-60–64 | CCMP-08, CCMP-16 | CTS-027, CTS-028 | CT-5.1–CT-5.4 |
| CFR-34 | SCR-05, 07 | CAPI-54 | CCMP-15 | CTS-029, 055 | CT-4.0, CT-6.1 |
| CFR-35, 37 | SCR-02, 03 | CAPI-72 | CCMP-01, 08 | CTS-015 | CT-6.2, CT-6.6 |
| CFR-36 | SCR-06, 07 | CAPI-20–49 | CCMP-01, 04–06, 09 | CTS-047–049 | CT-1.7, CT-1.8 |
| CFR-01–03, 08–10 | all | CAPI-01–17 | CCMP-10–12 | CTS-050–053 | CT-1.4, CT-1.9, CT-2.4 |
| CFR-06, 13–19, 24, 31 | SCR-02–04, 07 | CAPI-05, 06, 30–49 | CCMP-09, 14, 16 | CTS-054, 056–059 | CT-3.2, CT-3.7, CT-4.4, CT-5.3 |
| CNFR-06 | all | CAPI-01–06 | CCMP-10 | CTS-060 | CT-6.4 |
