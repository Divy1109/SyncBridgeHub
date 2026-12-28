# C07 · Console UX and Visual Design

**Status:** Proposed · v0.1.1 · 17 Dec 2026
**Owner role:** Product designer · **Source of truth for:** layout, the three visual identities, the component inventory, motion rules, accessibility and content style
**Related:** [C03 functional spec](C03-CONSOLE-FUNCTIONAL-SPEC.md) · [C04 §7 data bindings](C04-CONSOLE-ARCHITECTURE.md#7-data-bindings-what-each-visual-is-drawn-from) · [C02 requirements](C02-CONSOLE-REQUIREMENTS.md)

## 1. Design goals

1. **One glance tells the story:** where the transaction is, what broke, what the system is doing about it.
2. **Cause and effect are adjacent:** the button that breaks something sits below the panel where its effect appears.
3. **Nothing pretends:** recorded, unknown and stale states look different from live ones.
4. **Readable on a projector:** presentation mode works at 1280×720 from the back of a room.

## 2. Layout

### Opening either application

A bookmark returns to the selected task after authentication. The root chooser is optional. The application name is the first heading and the browser title starts with the selected record or worklist. Opening a related record in another app preserves the source tab. Each application owns its own search and recent selection. There is no global “current order” shared across tabs.

```text
Mock ERP / Today                                [Search orders, customers, SKUs]
Work to fulfil                  Status     Reservation     Next action
Selected Northwind order        Confirmed  Held            [Pick…] [View order]
Stock requiring attention       On hand    Reserved        Available
Selected SKU                    6          0               6       [Inventory]
Recent outbound events          Aggregate  Version         Published / pending
```

```text
SyncBridge Hub / Operations                     [Find ID, reference or correlation]
Needs attention                 Evidence                   Next action
Dead-letter command             Failure code · age         [Inspect message]
Open address conflict           Record · changed fields    [Compare values]
Recent transactions             Business outcome           Integration outcome
Selected sale                   Rejected                   Compensated [Inspect]
Health by source                Listener · Queues · Circuit · Governor · Read age
```

On either home page the highest priority row links to its source record. When no work is waiting, show “No matching work in this result” and the active filters. Hide any count with incomplete coverage or label its scope. A failed data source has its own Retry action. It never clears other sections.

### Mock ERP · a warehouse desk

```text
Mock ERP    Today   Orders   Inventory   Customers   Products   More ▾     Switch app
Local · Live · ERP read 4s ago                         [Find order, reference or SKU]
Orders / Confirmed      Filter: ready to pick     [Refresh]      [Back to worklist]
Order      Customer            Status       Stock        Order detail · SO-104
SO-104     Northwind Traders   Confirmed    Held         Lines   Reservation   Events
SO-105     Northwind Traders   Picking      Held         PUMP-100   2 × unit price
                                                         Total in order currency
                                                         Held 2 · Available after holds 6
                                                         [Start picking]  [Ship…]
                                                         View related transaction ↗
```

Illustrative records and counts throughout. Today prioritises orders awaiting fulfilment, stock exceptions and recent changes. Each count links to the filtered list and states coverage. “More” contains Prices, Reservations and Events. A warehouse user can stay here from search through delivery. The selected row opens a split detail at wide sizes and a full page at laptop width. The order header carries external reference and status. A short history shows only related outbound events actually found. Missing details have a local Retry.

Ship opens a review of items and held quantities with a warning that shipping consumes the reservation. Confirm once, disable while pending and reload order and affected stock. Show “Shipped · waiting for Salesforce verification” while downstream evidence is pending. Delivery is a separate action. Inventory shows on hand − reserved = available. A stock edit previews the result and explains that it emits no sync event. Price and address forms compare current and proposed values and keep editing context on conflict.

### SyncBridge Hub · an operations workspace

```text
SyncBridge Hub    Operations   Transactions   Queues   Recovery   Experiments    Switch app
Demo · Live · status fetched 4s ago                         [Find record or correlation]
Operations / Transactions / selected sale                    [Open ERP] [Salesforce ↗]
Business  Order rejected                 Integration  Compensated
10 requested, 6 available. The ERP order was cancelled. Salesforce shows Failed.
Overview   Steps   Messages   Changes   Evidence
✓ Customer → ✓ Create order → × Reserve stock       · Confirm     · Write back
                    ↳ ✓ Cancel order → ✓ Report failure to Salesforce
Time       Observation                  Source / ID                  [Inspect]
…          Reservation rejected         Saga step S3                Why compensate?
…          Order cancelled               ERP order                   View record
System health ▸    Queues ▸    Flows ▸    Governor ▸                 [Latest]
```

Operations opens with work needing attention, a recent activity list and source health. Selecting a sale puts its outcome above system-wide health. Queues drills into inbox and DLQ worklists. Recovery groups conflicts, reconciliation and flows. Governor shows current samples and their age. Experiments uses the same permission and ownership checks as Playground. A detail drawer answers what, why, inputs, outputs, elapsed time, IDs and next eligible action. Each value has a source or an explicit gap.

```text
Recovery / Dead letters      [Open] [By command]       Selected item · ERP command
Failure and last evidence    Original command ID       Related order / correlation
Remedy                       [Preview replay]          [Discard…] admin only
Review                       Hub preview · effects and risk
Reason                       [Explain the action…]     [Cancel] [Confirm replay]
Result                       Item REPLAYED             ERP verification pending
```

For local-only confirmation show “Review only · no Hub preview available”. Show disabled reasons for malformed bodies, stale versions and insufficient rights. Conflict detail compares base, Salesforce and ERP by field. Keep proposed resolution separate from verified convergence. Drift detail shows ownership, policy, repair status and any masked failure.

### Experiment review in Hub

```text
Experiments / Lost response after commit        Local lab · Live execution
Target     Create order · dedicated ERP         Once · expires in 5 min
Effect     The order may commit even if the caller sees a timeout.
Before     Verify exclusive access · native expiry · role · budget
Actions    [Cancel] [Arm once]                  Active: [Stop my experiment]
Verify     Rule evidence | Commit evidence | Matching orders | Salesforce result
Cleanup    Owned rule · expired                 Business records retained
```

Show the live, lab or recorded badge before the primary action. Never put a destructive button on a health card. A recorded proof opens with Play, Step and Speed, source test and capture date. It has no mutation controls. The equivalent compact Playground drawer uses the same review and stop flow.

### Playground · optional cross-system presentation

Playground (SCR-02) at 1440×900:

```text
┌──────────────────────────────────────────────────────────────────────────────┐
│ Switch app ▾   Playground   Scenarios   Transactions   Settings      ◉ demo  │
│ ⚠ ERP fault armed (SIM-01, 4:12 left) · timing preset ON · data 1 s old      │  mode banner (CFR-04)
├───────────────────┬────────────────────────────────────┬─────────────────────┤
│ SALESFORCE ORG    │ SYNCBRIDGE HUB                     │ MOCK ERP            │
│ Accounts ▸        │  PE/CDC → Inbox → Saga → Outbox    │ Customers ▸         │
│ Opportunities ▸   │   Command → SQS → Consumer → ERP   │ Products · Stock ▸  │
│ Products ▸        │   ERP → SQS → Inbox → SF writer    │ Sales orders ▸      │
│ [Create order]    │  [saga stepper S1 S2 S3│S4 S5]     │ Reservations ▸      │
│ [Closed Won]      │  health: circuit ● lanes ▮▮▯ flows │ [Ship] [Deliver]    │
│ Sync status ●     │  queues: inbox 0 · outbox 1 · DLQ 0│ [Update address]    │
├───────────────────┴────────────────────────────────────┴─────────────────────┤
│ ⚡ FAILURE SIMULATOR  Live: [ERP down][Timeout][Slow][Lost response][Stock]…  │
│                       Lab: [SQS cut][DB cut]  Recorded: [Crash][Replay ID]   │
├──────────────────────────────────────────────────────────────────────────────┤
│ Order rejected · Compensated · 10 requested, 6 available. ERP cancelled.     │
│ Evidence         ✓ Customer    ✓ Draft order    × Reserve stock              │
│                03.4 ↶ C2 cancelled · 03.6 ↶ C0 Salesforce FAILED            │
└──────────────────────────────────────────────────────────────────────────────┘
```

| Region | Width | Collapses at 1280 |
|---|---|---|
| Salesforce panel | 25 % | Keep Opportunity, SKU, quantity and status visible |
| Hub panel | 45 % | Condense to current step, outcome and inspect action |
| ERP panel | 30 % | Keep order, availability and reservation visible |
| Simulator | full width, 1 row | becomes a drawer |
| Timeline | full width, 3 rows | 1-row strip, expands on click |

At 1280×720 use a compact header with current step, progress and Next. Keep the simulator closed until requested. Pin the outcome sentence above the timeline strip. Use a 280 px step rail only when the remaining canvas and panels fit. At higher zoom stack regions in reading order. Large forms and the inspector replace the detail region and return focus to the invoking control.

**Audience controls** preserve selection. Business shows record names, values, what changed and what to do. Developer expands into IDs, attempts, queue evidence and sanitised fields. Guided adds a question and explanation to each checkpoint. Presentation mode keeps a distinct “Live · paced”, “Live · latest”, “Recorded” or “Lab” label. A playback pause never freezes freshness warnings or stop controls.

**Shared states** use a labelled skeleton on first load, a useful next action for empty results, and a distinct access-denied or unavailable message. Retain last good data with timestamp on disconnect, disable unsafe actions, and show “Outcome unknown · check source” for an ambiguous write. Never replace missing values with zero. On an expired session clear private data before sign-in.

## 3. Three visual identities

Each system has its own identity so the audience always knows whose screen a piece of data belongs to. None imitates a real product's branding: the Salesforce panel is labelled "Salesforce org (via API)" and uses no Salesforce logo, font or Lightning components.

| System | Accent (light theme) | Surface | Typeface | Icon set | Character |
|---|---|---|---|---|---|
| Salesforce org | Sky blue `#0b6bcb` *(proposed)* | White cards | System UI sans | Outline | CRM records: names, stages, owners |
| SyncBridge hub | Indigo `#4338ca` | Slate canvas | System UI sans + monospace for IDs | Duotone | Machinery: nodes, arrows, counters |
| Mock ERP | Amber `#b45309` | Warm grey tables | Monospace for codes, sans for text | Filled | Ledger: codes, quantities, statuses |

Shared status colours, each paired with an icon and a word (never colour alone): success green ✓, failed red ✗, retrying amber ↻, compensating violet ↶, waiting grey ◷, duplicate blue ≡, stale/unknown hatched grey ?. Dark theme tokens are derived and checked for contrast in CT-3.2. Final colours and the token file are produced in CT-2.1 and validated with the contrast checker (4.5:1 text, 3:1 graphics).

## 4. Component inventory

| Component | Used in | Notes |
|---|---|---|
| App frame, worklist, detail and review form | SCR-06, 07 | Each application owns its navigation, page titles, breadcrumbs, data age, shortcuts and error boundary |
| Compact panel | SCR-02 | Composes shared record and action components |
| Record list and record card | Salesforce, ERP panels | Focus ring links to other panels |
| Order form | Salesforce panel | Product picker from CAPI-16, quantities 1–100 |
| Address editor | Salesforce, ERP panels | Codes, not names, matching the hub's mapping (FC-49, FC-51) |
| Flow canvas | Hub panel | SVG; nodes, arrows, transaction token, counters; keyboard focusable nodes with descriptions |
| Saga stepper | Hub panel, inspector | Steps with pivot marker; compensations drawn under their steps |
| Health strip | Hub panel | Listener, circuit, lanes, flows, DLQ, conflicts, last recon |
| Timeline | Playground, inspector | Virtualised list; icons + text; real timestamps |
| Simulator control | Simulator | Tier badge, parameters (sliders with numeric input), TTL, arm/disarm, "uses: ERPADM-01" disclosure |
| Active fault chip | Banner, simulator | Countdown; external faults marked |
| Confirmation dialog | Recovery actions | Hub preview where supported, local review elsewhere, risk, reason, version, confirm |
| Conflict comparison | Hub panel, inspector | Three columns, differing fields highlighted |
| Drift table | Inspector | Diff type, values, action, status |
| Explanation card | Scenario rail, tooltips | "What happens", "Why it works", links |
| Recorded banner | SCR-08 | Diagonal "Recorded · not live" band, date, commit |
| Stale overlay | Any panel | Dims content, states the reason |
| Evidence viewer | Inspector | Permitted, sanitised JSON only. Copy respects masking. |

## 5. Motion rules

1. Motion only follows a real transition (CNFR-01). Nothing moves on a timer.
2. Paced playback (default): transitions play in order, at least 400 ms each, with the real timestamp printed; a "behind by n" badge when the queue grows; real-time toggle in presentation mode.
3. Animate only observed transitions. A retry shows its layer and any returned attempt or deadline. Offer Jump to latest. Never animate inferred queue receives.
4. Counters animate numerically, never by sliding bars alone.
5. `prefers-reduced-motion`: no travel animation; nodes change state with a 150 ms fade and the timeline carries the story.
6. No looping or decorative animation; nothing flashes more than 3 times a second.

## 6. Accessibility

- WCAG 2.2 AA (CNFR-08); axe checks in component tests and Playwright.
- Every canvas node is a button or a labelled group with a text description of its state ("Saga, step 3 of 5, Reserve stock, failed: out of stock, attempt 1").
- An `aria-live="polite"` region announces timeline entries for the focused transaction, throttled to one announcement per 2 s.
- Full keyboard path through SCN-01: tab order follows the panels left to right; shortcuts in presentation mode (`N` next step, `R` real time, `F` focus search) are listed on `?` and can be turned off.
- Focus is never moved by live updates.
- Text equivalents for every icon; status always has a word.

## 7. Content style

- Plain English, the hub documents' terms ([24](../24-GLOSSARY.md)); sentence case; no exclamation marks.
- Give an observed fact and a next step. “ERP returned 503. The command is pending. Check again after the next attempt.” Show a retry time only if returned.
- IDs (correlation, command, saga) in monospace with a copy button; shortened in place (`0193b8e2…7f80`), full on hover.
- "Why it works" texts are short (≤ 60 words) and link to the mechanism, the FC row and the ADR.
