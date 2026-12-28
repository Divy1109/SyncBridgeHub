# C01 · Console Overview

**Status:** Proposed · v0.1.1 · 17 Dec 2026
**Owner role:** Technical product manager · **Source of truth for:** the console's purpose, audiences, scope, success criteria and run modes
**Related:** [C00 index](C00-CONSOLE-INDEX.md) · [C02 requirements](C02-CONSOLE-REQUIREMENTS.md) · [01 project overview](../01-PROJECT-OVERVIEW.md) · [demo script](../demo-script.md)

## 1. Why build it

SyncBridge's product is its failure handling: duplicates, lost responses, out-of-order events, quota pressure, drift and outages each have a named mechanism and a proving test. Today that is visible only to someone who reads the documents, runs the test suite, or follows the [demo script](../demo-script.md). The demo script itself needs an AWS CLI login, SSM Run Command for every ERP admin call, the Salesforce UI, the Sync Monitor LWC, and a shell, all at once, with a presenter switching between five windows.

**Two new frontends, one existing CRM.** A warehouse operator opens Mock ERP to pick and ship. An integration operator opens SyncBridge Hub to investigate and recover a transaction. Both are complete destinations from the first usable release, with their own landing page, navigation, search, record links and action flows. Salesforce Lightning and Sync Monitor remain the native third experience.

The optional Playground brings a small Salesforce sales form and projections of the same ERP and Hub records together for a presenter. A user can work all day in either application without opening it. One proposed web build, shared sign-in and backend-for-frontend (BFF) keep deployment small. Independent deployment and separate credentials would require a different decision.

The aim, in the owner's words: *someone should open SyncBridge, create an order, break something intentionally, watch the system recover and understand exactly why it works.*

## 2. Audiences

| Audience | What they want | What the console gives them | Access ([C06 §3](C06-CONSOLE-SECURITY.md#3-roles-and-capabilities)) |
|---|---|---|---|
| **Presenter** (the owner) | Run a live, repeatable demo without a shell | Guided scenarios, presets, scoped reset, presentation mode | Salesforce sign-in, operator or admin |
| **Technical reviewer**, watching | See that the failure handling is real, not a slide | The flow canvas, timeline, inspector with source-backed evidence, links to the proving tests and ADRs | Watches the presenter's screen; may get a viewer sign-in later ([COQ-01](C11-CONSOLE-RISKS-ASSUMPTIONS-AND-QUESTIONS.md#4-open-questions)) |
| **Engineer working on SyncBridge** | Exercise a change end to end on a laptop | Local mode with lab controls (network cuts) and the transaction inspector | Local sign-in with the developer's own org |
| **Operator** (the hub's existing persona) | Repair things | Not a new need: the Sync Monitor LWC stays the operator tool. The console reuses the same ops-api actions for its recovery buttons | Same roles as the LWC |

## 3. Scope

### 3.1 In scope (v1 of the console)

| Deliverable | Minimum user outcome | Slice |
|---|---|---|
| Mock ERP and SyncBridge Hub | Manage orders, stock, prices and customers in ERP. Investigate and recover real work in Hub. Both applications must pass together. | CS1 |
| Additional business actions and Playground | Create a draft on an existing Account, win it, follow it in Hub and ship in ERP using the same forms and records | CS2 |
| Live transaction view | Follow observed steps, queues, compensation and write-back in Hub or Playground | CS3 |
| Recovery and failure controls | Investigate, confirm and verify repairs. Gate 14 live mechanisms, 3 local experiments and 4 recorded proofs individually. | CS4 |
| Guided scenarios | Rehearse the eight demo stories and four extensions with evidence and cleanup | CS5 |
| Presentation and deployment | Rehearse on a laptop, harden reset, measure and validate the optional AWS route | CS6 |

### 3.2 Out of scope

| Item | Why | Where it could go |
|---|---|---|
| Any change to hub business logic, saga steps, policies or delivery guarantees | The console demonstrates; it does not change what is demonstrated | — |
| A second Salesforce UI that imitates Lightning | The real Lightning UI and the Sync Monitor LWC stay available. The console's Salesforce panel is a plain panel clearly labelled as acting on the org through the API | — |
| Replacing the Sync Monitor LWC | The LWC is the operator tool inside Salesforce, proven in the org (TS-020) | — |
| An offline Salesforce simulator (fake Pub/Sub and REST as a container) | It would be a new service. v1 needs the Developer Edition org, in both modes | [COQ-04](C11-CONSOLE-RISKS-ASSUMPTIONS-AND-QUESTIONS.md#4-open-questions) |
| Anonymous public access with actions | Actions spend the org's daily API allocation and change shared state | [COQ-01](C11-CONSOLE-RISKS-ASSUMPTIONS-AND-QUESTIONS.md#4-open-questions) |
| Killing the hub process from the UI | Unsafe outside a test harness; the crash suite (TS-101) proves it | Recorded proof SIM-18 |
| Mobile layout | A three-panel live view needs a desktop width | Read-only tablet layout only |
| New messaging systems, microservices beyond the one console container, or infrastructure redesign | the owner's constraint | — |

## 4. Success criteria

| # | Criterion | Measured by |
|---|---|---|
| 1 | From either app's bookmark, sign in and complete the CS1 journey without another page open. Later, win a sale and verify completion within two minutes *(proposed)*. | CTS-047–049 and SCN-01 evidence |
| 2 | Every requested failure has a stated execution boundary. Enable only verified controls or labelled proofs. | [C03 §5.2](C03-CONSOLE-FUNCTIONAL-SPEC.md#52-coverage-of-the-requested-failures) |
| 3 | Every animated state on screen comes from a field the hub, the ERP or the org returned | CTS-020 to CTS-023 (data-binding tests) and [C04 §7](C04-CONSOLE-ARCHITECTURE.md#7-data-bindings-what-each-visual-is-drawn-from) |
| 4 | Repeat each enabled scenario three times locally on dedicated data. On AWS verify only authorised, safe paths. Report blocked checkpoints, skipped tiers and recorded segments separately. | Per-run evidence |
| 5 | No ERP admin endpoint, API key or signing key is reachable from a browser | CTS-030 to CTS-033; ZAP baseline against the console |
| 6 | The console stays within its budgets: at most 55 ops-api reads a minute for its observer, and the org call cap per day | CNFR-04, CNFR-05; budget meters on the Settings screen |
| 7 | The hub test suite stays green; only the changes listed in [C05 §6](C05-CONSOLE-INTERFACES.md#6-changes-to-existing-systems) touch existing code | `./mvnw verify`, ArchUnit |

## 5. Run modes

| Aspect | `local` (laptop) | `demo` (AWS stack) |
|---|---|---|
| Started by | Compose with the console overlay (C09 §1) | `deploy.yml` with the console image |
| Hub, ERP, queues | Local Compose (PostgreSQL, ElasticMQ, mock ERP) | Topology A (RDS, SQS FIFO, EC2) |
| Salesforce | The Developer Edition org, through the developer's git-ignored `.env` ([19 §11](../19-INFRASTRUCTURE-AND-DEPLOYMENT.md#11-local-development)). One hub per org at a time ([CASM-01](C11-CONSOLE-RISKS-ASSUMPTIONS-AND-QUESTIONS.md#3-assumptions)) | The same org |
| Console URL | `http://localhost:8095/console/` | `https://<duckdns host>/console/` behind Caddy |
| Hub token issuer | Separate console test key and issuer | Console issuer key from SSM (ADR-0022) |
| Failure catalogue | Eligible live controls plus three isolated network controls with lab enabled | Eligible live subset only, subject to ownership and isolation |
| Demo timing preset | On by default: short retry delays and reconciliation settle window ([C03 §7](C03-CONSOLE-FUNCTIONAL-SPEC.md#7-demo-timing-preset)) | Off unless the owner sets the SSM values for a demo day |
| Cost | 0 | Inside the stack's about US$1.25 a day *(proposed: measured in CT-6.4)* |

The mode, lab state and timing preset are always shown in the header banner (CFR-04), so nobody mistakes shortened delays for production behaviour.

## 6. Principles

1. **Real, or labelled.** A failure is caused by an existing mechanism, and a visual shows a state that a system reported. Anything recorded or simulated says so on screen.
2. **The console is a client, not a system of record.** It keeps no database. Everything it shows can be rebuilt from the hub, the ERP and the org.
3. **Nothing new in the browser that the hub's security model forbids.** ERP admin calls, the ERP API key and token signing stay on the server side.
4. **Explain, don't decorate.** Each step links to the mechanism, the failure case (FC) and the ADR that explain it.
5. **Budgets are visible.** ops-api reads, org API calls and the hub's governor lanes are on screen, so the demo cannot quietly exhaust the org.
6. **Minimal change to what exists.** The console needs a short list of additions elsewhere ([C05 §6](C05-CONSOLE-INTERFACES.md#6-changes-to-existing-systems)); each one has a reason and a test.
