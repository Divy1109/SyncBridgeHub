# C00 · SyncBridge Interactive Console · Documentation Index

**Status:** Proposed · v0.1.2 · 17 Dec 2026 · local fixture frontend approved and implemented, local live integration approved
**Owner role:** Documentation lead · **Source of truth for:** the list of console design documents, their purpose, the console ID prefixes and the reading paths
**Related:** [00 master index](../00-MASTER-DOCUMENTATION-INDEX.md) · [24 glossary](../24-GLOSSARY.md)

[Run the local fixture frontend](../../console/README.md) to try both applications and the Playground. For the approved read-only window, use the [live guide](../../console/LIVE.md).

**Two new applications from the first usable release.** Open [Mock ERP or SyncBridge Hub](C03-CONSOLE-FUNCTIONAL-SPEC.md#21-application-map-and-task-ownership) directly. Each has its own home, task navigation, deep links and verified actions. Keep Salesforce Lightning and Sync Monitor. Add Playground as an optional composition after both standalone journeys work.

Start the review with the [workspace wireframes](C07-CONSOLE-UX-AND-VISUAL-DESIGN.md#2-layout), [first delivery gate](C10-CONSOLE-ROADMAP.md#2-slices-milestones-and-budget) and [approval questions](C11-CONSOLE-RISKS-ASSUMPTIONS-AND-QUESTIONS.md#4-open-questions). One proposed browser build and BFF serve both experiences. Independent deployment is outside this proposal. Target backend is Hub v1.0.1. [C05 §6](C05-CONSOLE-INTERFACES.md#6-changes-to-existing-systems) separates required additions from released behaviour.

## 1. Start here

| If you are… | Read, in order | Time |
|---|---|---|
| **the owner, approving the plan** | [C01 overview](C01-CONSOLE-OVERVIEW.md) → [C11 §4 open questions](C11-CONSOLE-RISKS-ASSUMPTIONS-AND-QUESTIONS.md#4-open-questions) → the four ADRs ([0021](../adr/0021-console-spa-and-bff.md), [0022](../adr/0022-console-authentication.md), [0023](../adr/0023-console-live-updates.md), [0024](../adr/0024-console-failure-simulation-boundary.md)) → [C10 roadmap](C10-CONSOLE-ROADMAP.md) | 60 min |
| **An engineer starting a console task** | The task in [C10 §5](C10-CONSOLE-ROADMAP.md#5-tasks) → the documents it names → [C04 §8 standards](C04-CONSOLE-ARCHITECTURE.md#8-repository-layout-and-coding-standards) | 20 min |
| **Designing a screen** | [C03](C03-CONSOLE-FUNCTIONAL-SPEC.md) → [C07](C07-CONSOLE-UX-AND-VISUAL-DESIGN.md) → [C05](C05-CONSOLE-INTERFACES.md) for the data behind it | 40 min |
| **Adding a failure control** | [C03 §5 simulator catalogue](C03-CONSOLE-FUNCTIONAL-SPEC.md#5-failure-simulator-catalogue) → [ADR-0024](../adr/0024-console-failure-simulation-boundary.md) → [C06 §6](C06-CONSOLE-SECURITY.md#6-upstream-allow-lists) → [C08 §4](C08-CONSOLE-TESTING.md#4-test-catalogue) | 30 min |

## 2. Document register

| # | Document | Answers | Owner role | IDs it defines |
|---|---|---|---|---|
| C00 | [Console index](C00-CONSOLE-INDEX.md) | Where is everything? | Documentation lead | — |
| C01 | [Overview](C01-CONSOLE-OVERVIEW.md) | Why the console, for whom, in and out of scope, success criteria, run modes | Technical product manager | — |
| C02 | [Requirements](C02-CONSOLE-REQUIREMENTS.md) | What the console must do and how well | Technical product manager | CFR, CNFR |
| C03 | [Functional specification](C03-CONSOLE-FUNCTIONAL-SPEC.md) | Screens, use cases, failure controls, guided scenarios, reset | Product manager + architect | SCR, CUC, SIM, SCN |
| C04 | [Architecture](C04-CONSOLE-ARCHITECTURE.md) | Containers, components, data flow, live model, data bindings, layout, standards | Principal architect | CCMP |
| C05 | [Interfaces](C05-CONSOLE-INTERFACES.md) | Console contracts, upstream evidence, targeted ERP additions and proposed governed delegation | API designer | CAPI, CEVT, CHG |
| C06 | [Security](C06-CONSOLE-SECURITY.md) | Sign-in, roles, sessions, tokens, allow-lists, browser protections, threats | Security architect | CTHR |
| C07 | [UX and visual design](C07-CONSOLE-UX-AND-VISUAL-DESIGN.md) | Layout, visual identities, components, motion rules, accessibility | Product designer | — |
| C08 | [Testing](C08-CONSOLE-TESTING.md) | Test levels, tools, catalogue, gates, evidence | QA architect | CTS |
| C09 | [Infrastructure and operations](C09-CONSOLE-INFRASTRUCTURE-AND-OPERATIONS.md) | Local and AWS set-up, CI, configuration, cost, runbooks | DevOps engineer | CRB |
| C10 | [Roadmap](C10-CONSOLE-ROADMAP.md) | Slices, milestones, tasks, estimates, critical path | Engineering manager | CS, CM, CT |
| C11 | [Risks, assumptions and questions](C11-CONSOLE-RISKS-ASSUMPTIONS-AND-QUESTIONS.md) | What could go wrong, what is assumed, what the owner must decide | Engineering manager + architect | CRSK, CASM, COQ |

Proposed ADRs (register in [08 §2](../08-ARCHITECTURE-DECISION-RECORDS.md#2-adr-index)):

| ADR | Decides |
|---|---|
| [0021](../adr/0021-console-spa-and-bff.md) | Independent ERP and Hub applications in one web build with one BFF |
| [0022](../adr/0022-console-authentication.md) | Verified Salesforce identity, separate issuer and governed delegation |
| [0023](../adr/0023-console-live-updates.md) | One server-side observer polls the ops-api within a fixed budget and pushes changes to browsers over Server-Sent Events |
| [0024](../adr/0024-console-failure-simulation-boundary.md) | Failures are triggered only through existing mechanisms; lab-only network cuts; labelled recorded proofs for the rest |

## 3. Console ID prefixes

Console IDs are defined once, in the document named, and registered in [24 §3](../24-GLOSSARY.md#3-id-prefixes). They never reuse a hub prefix: hub IDs (FR, API, ERPADM, FC, TS, T…) keep their meaning and are only referenced here.

| Prefix | Meaning | Range at v0.1.0 | Defined in |
|---|---|---|---|
| CFR- / CNFR- | Console functional / non-functional requirement | 01–37 / 01–16 | [C02](C02-CONSOLE-REQUIREMENTS.md) |
| SCR- | Screen or view | 01–09 | [C03 §2](C03-CONSOLE-FUNCTIONAL-SPEC.md#2-screens) |
| CUC- | Console use case | 01–13 | [C03 §4](C03-CONSOLE-FUNCTIONAL-SPEC.md#4-use-cases) |
| SIM- | Failure control | 01–21 | [C03 §5](C03-CONSOLE-FUNCTIONAL-SPEC.md#5-failure-simulator-catalogue) |
| SCN- | Guided scenario | 01–12 | [C03 §6](C03-CONSOLE-FUNCTIONAL-SPEC.md#6-guided-scenarios) |
| CCMP- | Console component | 01–19 | [C04 §4](C04-CONSOLE-ARCHITECTURE.md#4-components) |
| CAPI- / CEVT- | Console API endpoint / live stream event | 01–72 / 01–11 | [C05](C05-CONSOLE-INTERFACES.md) |
| CHG- | Change to an existing system | 01–10 | [C05 §6](C05-CONSOLE-INTERFACES.md#6-changes-to-existing-systems) |
| CTHR- | Console threat | 01–16 | [C06 §9](C06-CONSOLE-SECURITY.md#9-threat-model) |
| CTS- | Console test | 001–060 | [C08 §4](C08-CONSOLE-TESTING.md#4-test-catalogue) |
| CRB- | Console runbook | 01–06 | [C09 §8](C09-CONSOLE-INFRASTRUCTURE-AND-OPERATIONS.md#8-runbooks) |
| CS / CM / CT- | Console slice / milestone / task | CS0–CS6 / CM0–CM6 / CT-0.1–6.7 | [C10](C10-CONSOLE-ROADMAP.md) |
| CRSK- / CASM- / COQ- | Console risk / assumption / open question | 01–16 / 01–14 / 01–13 | [C11](C11-CONSOLE-RISKS-ASSUMPTIONS-AND-QUESTIONS.md) |

## 4. Conventions

- Every document has a header block: status, owner role, source of truth, related documents.
- *(proposed)* marks a number that is a target, not a measurement. Measured numbers will come from `docs/evidence/console-*.md` files, as for the hub.
- "Hub" means `syncbridge-hub`; "ERP" means `mock-erp`; "org" means the Salesforce Developer Edition org; "BFF" means the console's backend-for-frontend.
- Hub contracts stay where they are: the ops-api in [11](../11-API-SPECIFICATION.md), the mock ERP in [12 §3](../12-INTEGRATION-DESIGN.md#3-erp-integration-mock-erp-contract). When a console change touches them (C05 §6), the hub documents are updated in the same commit as the code.

## 5. How this package maps to the hub's

| Hub document | Console counterpart | Note |
|---|---|---|
| 01 overview, 05 requirements | C01, C02 | Same requirement format (objective, actor, preconditions, behaviour, postconditions, acceptance criteria, dependencies) |
| 06 functional spec, 13 workflows | C03 | Screens, use cases, failure controls and scenarios replace business workflows: the console has no business logic |
| 07 architecture, 09 stack, 18 standards | C04 | Plus ADR-0021 and ADR-0023 |
| 11 API, 12 integration | C05 | The console API and every upstream call it makes |
| 14 security | C06 | Plus ADR-0022 |
| 17 testing | C08 | |
| 15, 16, 19 operations | C09 | |
| 20 roadmap | C10 | |
| 21 risks, 22 assumptions | C11 | |
| 10 database | — | The console keeps no database ([C04 §6](C04-CONSOLE-ARCHITECTURE.md#6-state-and-what-the-console-never-stores)) |
