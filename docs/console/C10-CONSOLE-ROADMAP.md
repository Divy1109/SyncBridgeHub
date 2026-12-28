# C10 · Console Roadmap

**Status:** Proposed · v0.1.2 · 17 Dec 2026
**Owner role:** Engineering manager with the staff engineer · **Source of truth for:** console slices (CS0–CS6), milestones (CM0–CM6), tasks (CT-x.y), estimates, dependencies and the owner's approval gates
**Related:** [C02 requirements](C02-CONSOLE-REQUIREMENTS.md) · [C08 testing](C08-CONSOLE-TESTING.md) · [C11 risks](C11-CONSOLE-RISKS-ASSUMPTIONS-AND-QUESTIONS.md) · [20 hub roadmap](../20-IMPLEMENTATION-ROADMAP.md)

**Fixture delivery · 17 Dec 2026.** The owner approved the frontend with local fixtures. [Both applications](../../console/README.md) and the Playground, simulator and scenario views can be exercised independently of the live build sequence. CT-1.1, CT-1.7 and CT-1.8 have browser coverage against fixtures. The live sequence, estimates and acceptance gates below remain open.

**Local plan · 17 Dec 2026.** CT-1.2 gateway and dependencies, CT-1.3 issuer, CT-1.9 allowance, CT-1.4 org identity and CT-1.5 adapters use the approved local scope. The host-run gateway and isolated ERP probes cover part of CT-1.6 and simulation. Shared observer, exclusive writer tests and deployment remain separate.

## 1. Planning basis

- **Order.** Deliver two usable applications together. Build the optional Playground from the same record, review and inspection features. Keep native Salesforce and Sync Monitor available throughout.
- **Working style:** as for the hub ([20 §1](../20-IMPLEMENTATION-ROADMAP.md#1-planning-basis)): one task at a time, and anything that changes architecture, a contract, the data model, a dependency or a security control stops for approval first.
- **Estimates** are provisional engineering effort, including tests and documentation. The first gate covers complete navigation and data-backed workflows for both applications, governed access and integration evidence. Re-estimate after real login, order and shipment. Review time, infrastructure approvals and waiting for org access are separate.
- **Vertical slices:** each ends with something demonstrable, its CTS rows green 3 runs in a row, and its documents updated.

## 2. Slices, milestones and budget

| Slice | Scope | Complexity | Entry | Exit milestone | Hours *(proposed)* | Cumulative |
|---|---|---|---|---|---|---|
| CS0 | Design review | Low | Draft | **CM0** the owner accepts or amends architecture and blocking decisions | 1 | 1 |
| CS1 | Independent ERP and Hub applications | High | CM0 | **CM1** Sign in at either deep link. Ship from ERP and inspect and resync from Hub without opening Playground. | 79 | 80 |
| CS2 | Sales and cross-system workflows | Medium | CM1 | **CM2** Win a draft, verify the hold, ship and verify consumption and Salesforce write-back. Re-estimate. | 23 | 103 |
| CS3 | Live evidence | High | CM2 | **CM3** Both apps and Playground stay in budget with two tabs, source age and honest timelines | 23 | 126 |
| CS4 | Safe recovery and experiments | High | CM3 | **CM4** Cleanup proven before arming, each enabled control verified, disabled or recorded cases labelled | 35 | 161 |
| CS5 | Guided scenarios | Medium | CM4 | **CM5** Repeated eligible runs with scoped cleanup and evidence per tier | 20 | 181 |
| CS6 | Presentation, verification and deployment | High | CM5 | **CM6** Release evidence and approved rollout, conditional on infrastructure gate | 23 | 204 |
| — | Contingency for governor design, org behaviour, fixtures and host memory | — | — | Revisit after CM2 | 36 | 240 |

**Reviewable MVP.** CM1 is the minimum usable product for warehouse and integration teams. For the first demo, prioritise SCN-01 and 02 by hand, then SCN-03 with a known shortage and no global fault. Add SCN-10 only after targeted cleanup and verifiable injection. The remaining controls and guided library do not block those demonstrations.

## 3. Critical path

```mermaid
flowchart LR
    CM0((CM0)) --> Base["Toolchain, shell, adapters, issuer"]
    Base --> Govern["CT-1.9 permit and feedback"] --> Auth["CT-1.4 sign-in"]
    Auth --> ERP["CT-1.7 Mock ERP"]
    Auth --> Hub["CT-1.8 SyncBridge Hub"]
    ERP --> CM1((CM1))
    Hub --> CM1
    CM1 --> Sale["CS2 Win and ship"] --> Live["CS3 Observed transaction"]
    Live --> Cleanup["CT-4.0 Cleanup gate"] --> Faults["CS4 Experiments and recovery"]
    Faults --> Guided["CS5 Guided runs"] --> Release["CS6 Evidence and rollout"]
```

Both paths into CM1 are mandatory. Arrows show dependencies, not staffing. Apply the approval gates in §6 before each affected task.

## 4. Streams

| Stream | Tasks | Components |
|---|---|---|
| Platform and security | CT-1.1–1.6, CT-1.9, CT-6.5 | CCMP-10–13, CCMP-19 |
| Applications and Playground | CT-1.7, CT-1.8, CT-2.1–2.7, CT-6.2 | CCMP-01–06, 09 |
| Live view | CT-3.1–3.7 | CCMP-05, 06, 09, 14 |
| Failure simulation | CT-4.0–4.7, CT-6.1 | CCMP-07, 15, 17, 18 |
| Scenarios | CT-5.1–5.5 | CCMP-08, 16 |
| Delivery and evidence | CT-6.3, 6.4, 6.6, 6.7 | — |

## 5. Tasks

Columns: task; depends on; deliverable · done when; requirements; components; tests; estimate (h).

### CS0 · Design baseline (1 h)
| ID | Task | Depends on | Deliverable · done when | Reqs | Comp. | Tests | h |
|---|---|---|---|---|---|---|---|
| CT-0.1 | Review by the owner | — | Resolve COQ-01–13 or record deferred features and gates. Review ADR-0021–0024. | all | — | — | (the owner ≈ 3) |
| CT-0.2 | **Apply the decisions**: update documents and ADR statuses | CT-0.1 | Package consistent; docs check 0 problems | all | — | docs check | 1 |

### CS1 · Both applications (79 h)
| ID | Task | Depends on | Deliverable · done when | Reqs | Comp. | Tests | h |
|---|---|---|---|---|---|---|---|
| CT-1.1 | Shared web build and both entry points | CM0 | Approved toolchain, routing and module checks. Both app layouts and keyboard navigation designed together, lazy sibling isolation. | CFR-36, CNFR-13 | CCMP-01, 19 | CTS-047, 049 initial | 4 |
| CT-1.2 | **BFF skeleton:** typed config with start-up checks, pino logs, correlation IDs, problem mapping, security headers, session rate limits, static serving, `/console/healthz` | CT-1.1 | Starts locally; refuses bad config | CNFR-06, 15 | CCMP-10 | CTS-004–006, 008 | 5 |
| CT-1.3 | **Hub: console issuer and settings block** (CHG-01, CHG-02) — stops for the owner's approval of the security change | CM0 | Hub tests for issuer and audit; API-01 settings; docs 11, 14, 17 updated; `./mvnw verify` green | CFR-04 | hub `ops` | hub TS rows, CTS-037, 038 | 5 |
| CT-1.4 | Salesforce session, CHG-05/06 | CT-1.2, CT-1.9, G-org | Real callback, role, return routes, revocation, CSRF and masking verified | CFR-01–03 | CCMP-10, 11 | CTS-001–005, 030–031, 050 | 7 |
| CT-1.5 | Hub and ERP adapters, CHG-03 and CHG-04 reads | CT-1.2, CT-1.3 | Detail contracts, source errors, operation identity, preview matrix and masking verified | CFR-11, 17, 24 | CCMP-12, 13 | CTS-007–009, 035–036, 053–054 | 6 |
| CT-1.6 | **Compose and CI:** `compose.console.yaml`, CI job (CHG-09), `.env.example`, README local section | CT-1.5 | CI job green on a push | CNFR-14, 16 | — | CI | 4 |
| CT-1.9 | Private governor permit and usage feedback (CHG-10) | CT-1.3, G-security | Enforce shared governor, cap and tags including role lookup. Verify denial, restart and architecture rules. | CNFR-05, 07 | CCMP-11, 12 | CTS-039, 051 | 10 |
| CT-1.7 | Mock ERP application | CT-1.4, CT-1.5, CT-1.6 | All SCR-06 destinations with real lists and details, search, filters, customer, product, price and inventory editing, fulfilment forms, shipment and event verification | CFR-11, 12, 36 | CCMP-01, 04, 09, 13 | CTS-011, 032, 043, 047, 049, 053 | 17 |
| CT-1.8 | SyncBridge Hub application | CT-1.4, CT-1.5, CT-1.6 | SCR-07 operational worklists, linked records, trace, steps, queue and incident detail, health, audited resync, conflict resolution, diff review and eligible replay with confirmation, eligibility and outcome checks | CFR-13–19, 24–27, 36 | CCMP-01, 05, 06, 09, 12 | CTS-022, 034, 044, 048, 049, 054 | 21 |

CM1 uses on-demand refresh with timestamps and the real APIs. Its operational controls apply to existing records. Experiments, global controls and the guided runner come later. Both routes must work from an empty tab against prepared synthetic records. CS3 adds continuous observation and CS4 unlocks more actions. A placeholder landing page or a full-screen Playground panel fails CM1.

### CS2 · Playground and cross-system actions (23 h)
| ID | Task | Depends on | Deliverable · done when | Reqs | Comp. | Tests | h |
|---|---|---|---|---|---|---|---|
| CT-2.1 | Compose the existing design system and switcher into Playground | CM1 | Cross-links preserve approved IDs and list context | CFR-05, 36 | CCMP-01, 02 | CTS-014, 049 | 3 |
| CT-2.2 | **Playground layout and record focus** (CAPI-32) | CT-2.1 | Focus from any panel highlights the others | CFR-05, 06 | CCMP-02 | CTS-014 | 4 |
| CT-2.3 | **Salesforce panel reads** and the org budget meter | CT-2.2 | Accounts, Opportunities, products shown; calls counted | CFR-07, CNFR-05 | CCMP-03, 11 | CTS-010, 039 | 3 |
| CT-2.4 | Salesforce draft, win and address changes | CT-2.3 | Tagged non-integration user edits propagate, no repeated writes after response loss | CFR-08–10 | CCMP-03, 11 | CTS-052, 053, 056 | 6 |
| CT-2.5 | Compact ERP and Hub components | CT-2.2 | Shared order, reservation, status and outcome in Playground | CFR-11, 13 | CCMP-02, 04, 05 | CTS-011, 014 | 2 |
| CT-2.6 | Reuse ERP edits and fulfilment in Playground | CT-2.5 | Review and verify stock, price, product and customer changes | CFR-12 | CCMP-04, 13 | CTS-043, 053 | 2 |
| CT-2.7 | SCN-01–03 manually with the org | CT-2.4, CT-2.6 | Verify draft, win, hold, shipment and a shortage using prepared stock. Recalibrate scope and estimates. | CFR-08–12 | — | CTS-040, 041, 043, 056 | 3 |

### CS3 · Live visualisation (23 h)
| ID | Task | Depends on | Deliverable · done when | Reqs | Comp. | Tests | h |
|---|---|---|---|---|---|---|---|
| CT-3.1 | **Observer and stream:** schedule within 55 reads/min, diffing, SSE with resume, health events, focus changes | CM2 | Budget proven with a fake clock and a soak | CNFR-02, 04 | CCMP-14, 09 | CTS-016–019 | 6 |
| CT-3.2 | **Flow canvas** with the bindings of C04 §7 | CT-3.1 | Every state bound; unknown drawn as such | CFR-13, CNFR-01 | CCMP-05 | CTS-020 | 4 |
| CT-3.3 | **Health strip and staleness** | CT-3.1 | Circuit, lanes, flows, listener; stale overlay | CFR-18, 19 | CCMP-05 | CTS-013 | 2 |
| CT-3.4 | **Saga stepper and counters** | CT-3.2 | Steps, compensations, attempts; counters equal API-01 | CFR-14, 15 | CCMP-05 | CTS-021 | 3 |
| CT-3.5 | **Timeline with paced playback and reduced motion** | CT-3.1 | Real timestamps; order preserved; motion rules of C07 §5 | CFR-16 | CCMP-06 | CTS-046 (partial) | 3 |
| CT-3.6 | Live transaction inspector | CT-3.1 | Add paced history, source gaps and authorised detail to the Hub inspector | CFR-17 | CCMP-06 | CTS-022, 057 | 3 |
| CT-3.7 | Shared live updates in both applications | CT-3.3, CT-3.4 | Tab isolation, no hidden sibling requests, replay after gaps | CFR-36 | CCMP-01, 05, 09 | CTS-049, 058 | 2 |

### CS4 · Cleanup, recovery and simulation (35 h)
| ID | Task | Depends on | Deliverable · done when | Reqs | Comp. | Tests | h |
|---|---|---|---|---|---|---|---|
| CT-4.0 | Cleanup prerequisite, CHG-04 targeted delete | CM3, G-fault | Review, verify and stop owned changes, preserve external changes, test independent teardown before enabling affected controls | CFR-34 | CCMP-15 | CTS-025, 026, 029, 055 | 6 |
| CT-4.1 | Simulator ownership and availability | CT-4.0 | Enforce exclusive run, validated targets, original expiry, restart and partial results | CFR-20–23 | CCMP-15 | CTS-024–026, 055 | 5 |
| CT-4.2 | Eligible live controls, shortage then lost response first | CT-4.1 | Verify enabled mechanisms and deny unsafe combinations | CFR-21 | CCMP-15, 11–13 | CTS-024, 059 | 8 |
| CT-4.3 | **Simulator UI, presets, active faults** | CT-4.2 | Controls, parameters, presets, chips with countdown | CFR-20–23 | CCMP-07 | e2e | 4 |
| CT-4.4 | Complete Hub recovery matrix | CT-4.0 | Correct preview type, expected version, actor audit, stale refusal and replay eligibility | CFR-24, 27 | CCMP-06, 12 | CTS-034, 044, 054 | 3 |
| CT-4.5 | Embed Hub conflict, drift and DLQ views in Playground | CT-4.4 | Three columns; diffs; failure history | CFR-25–27 | CCMP-06 | unit + e2e | 1 |
| CT-4.6 | **Lab tier:** Toxiproxy profile (CHG-08), lab adapter, SIM-15–17 | CT-4.1 | Cut and restore; absent in demo mode | CFR-28 | CCMP-17 | CTS-033, 045 | 5 |
| CT-4.7 | Recorded proofs and supplemental FC-09 evidence | CT-3.5 | Dated scrubbed evidence and separate playback | CFR-29 | CCMP-18 | CTS-023, 059 | 3 |

### CS5 · Guided scenarios (20 h)
| ID | Task | Depends on | Deliverable · done when | Reqs | Comp. | Tests | h |
|---|---|---|---|---|---|---|---|
| CT-5.1 | Scenario engine | CM4 | Exclusive mutating run per environment, evidence checkpoints, safe abandonment | CFR-31 | CCMP-16 | CTS-027, 055 | 4 |
| CT-5.2 | **Runner UI:** step rail, explanations, presenter prompts | CT-5.1 | Runs SCN-01 end to end | CFR-30, 32 | CCMP-08 | e2e | 3 |
| CT-5.3 | SCN-01, 02, 03, 10 then remaining stories | CT-5.2 | Links, truthful checkpoints and approved fallbacks | CFR-32 | CCMP-16 | CTS-028, 056–059 | 6 |
| CT-5.4 | **Demo timing preset:** local override file, demo SSM procedure, banner values | CT-1.3 | Banner shows the hub's values | CFR-33, 04 | — | CTS-038 | 2 |
| CT-5.5 | Repeat each enabled scenario three times in its permitted environment | CT-5.3, CT-5.4 | Record evidence, inconclusive outcomes and outstanding gaps per tier | CFR-30–33 | — | CTS-040–043, 059 | 5 |

### CS6 · Presentation, hardening and AWS (23 h)
| ID | Task | Depends on | Deliverable · done when | Reqs | Comp. | Tests | h |
|---|---|---|---|---|---|---|---|
| CT-6.1 | Harden recovery after interruption | CM5 | Repeat partial resets and restart tests with concurrent external changes | CFR-34 | CCMP-15 | CTS-029, 055 | 3 |
| CT-6.2 | Presentation and shortcuts across both applications and Playground | CM5 | Usable at 1280×720, keyboard-only tour | CFR-35, 36 | CCMP-01, 04, 05 | CTS-015, 046 | 3 |
| CT-6.3 | **Accessibility, browsers, performance** | CT-6.2 | axe clean; 3 browsers; Lighthouse targets | CNFR-03, 08, 09 | — | CTS-046, Lighthouse | 4 |
| CT-6.4 | AWS route, memory and cost, CHG-07 | CT-6.3, G-infra | Verify private ingress, both deep links and sustained SSE through Caddy | CNFR-11, 12 | CCMP-10 | CTS-060 | 5 |
| CT-6.5 | **Security checks:** ZAP baseline against `/console/`, Trivy, threat model review | CT-6.4 | ZAP 0 FAIL; CTHR residuals accepted or fixed | CNFR-06 | — | ZAP, CTS-030–033 | 3 |
| CT-6.6 | AWS-safe scenarios and optional run summary | CT-6.5 | Evidence, latency sample and explicit excluded tiers | CNFR-02, CFR-37 | — | CTS-040–042 eligible subset | 3 |
| CT-6.7 | **Release:** README, demo script with the console path, docs pass, version | CT-6.6 | CM6 met; the owner approves the release | all | — | docs check | 2 |

## 6. Approval gates

| Gate | When | What the owner approves |
|---|---|---|
| G-plan | CT-0.1 | Package, ADR-0021–0024, proposed dependencies, blocking COQs and deferred capabilities |
| G-security | Before CT-1.3 and CT-1.9 | Independent issuer, CHG-10 private contract, governor and storage design. Review with the owner before changing trust, schema or dependencies. |
| G-fault | Before CT-4.0 | Targeted ERP deletion, isolated lab teardown and permitted targets. Disable affected controls if declined. |
| G-org | CT-1.4 | Deploying the External Client App and the Apex class to the org |
| G-infra | CT-6.4 | The Terraform apply and the first console rollout; instance size (COQ-07) |
| G-release | CT-6.7 | The console release and its tag |

## 7. After the console

Future decisions include offline Salesforce, guest access, separate application deployments and richer instrumentation for exact HTTP retries or queue receipt times. Keep these outside v1.
