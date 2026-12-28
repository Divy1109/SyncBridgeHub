# 00 · Documentation Index

**Status:** v1.1.0 · 21 Dec 2026
**Owner role:** Engineering documentation lead · **Source of truth for:** the list of SyncBridge documents, their purpose, and the reading paths through them
**Related:** [README](../README.md) · [24 glossary and ID prefixes](24-GLOSSARY.md)

SyncBridge is a Salesforce ⇄ ERP integration hub (Java 21, Spring Boot, PostgreSQL, SQS FIFO, AWS) whose product is its failure handling: duplicate, lost, out-of-order and replay-expired events, API quota pressure and silent drift each have a named mechanism and a proof.

Most of these documents were written as the design, before the code, so some passages still describe a plan. Where a document and the code differ, the code and the measured results in [`evidence/`](evidence/) win.

## 1. Start here

| If you want to… | Read, in order |
|---|---|
| **Review the project** | [01](01-PROJECT-OVERVIEW.md) → [07](07-SYSTEM-ARCHITECTURE.md) → [17 §4 failure catalogue](17-TESTING-STRATEGY.md#4-failure-catalogue-and-proving-tests) → [21 §4 limitations and trade-offs](21-RISK-REGISTER-AND-FUTURE-ROADMAP.md#4-known-limitations-and-deliberate-trade-offs) |
| **Run it** | [How to run](how-to-run.md) → [scenario test guide](scenario-test-guide.md) |
| **Work on the code** | [18](18-PROJECT-STRUCTURE-AND-STANDARDS.md) → [13 §2–§3](13-BUSINESS-LOGIC-AND-WORKFLOWS.md#2-concurrency-rules-and-lock-hierarchy) → [07 §5](07-SYSTEM-ARCHITECTURE.md) |
| **Operate it** | [06 §5 flows and kill switches](06-FUNCTIONAL-SPECIFICATION.md#5-flows-and-kill-switches) → [16 §6 alarms](16-OBSERVABILITY-AND-OPERATIONS.md#6-alerting) → [16 §7 runbooks](16-OBSERVABILITY-AND-OPERATIONS.md#7-runbooks) → [11 §3](11-API-SPECIFICATION.md#3-api-inventory) |
| **Follow one order end to end** | [06 §1 worked example](06-FUNCTIONAL-SPECIFICATION.md#1-worked-example-used-throughout) → [13 §6 diagrams](13-BUSINESS-LOGIC-AND-WORKFLOWS.md#6-diagrams) → [12 §4 messages](12-INTEGRATION-DESIGN.md#4-queue-and-message-contracts) → [10 §9 transactions](10-DATABASE-DESIGN.md#9-transaction-boundaries-sql-view) |

## 2. Documents

| # | Document | Answers | Main IDs it defines |
|---|---|---|---|
| 01 | [Project Overview](01-PROJECT-OVERVIEW.md) | Why SyncBridge, for whom, what is in and out of scope | — |
| 05 | [Product Requirements](05-PRODUCT-REQUIREMENTS.md) | What the system must do and how well; who may do what | FR, NFR |
| 06 | [Functional Specification](06-FUNCTIONAL-SPECIFICATION.md) | Use cases, journeys, business rules, flows, LWC behaviour | UC, BR |
| 07 | [System Architecture](07-SYSTEM-ARCHITECTURE.md) | Context, containers, components, roles, module rules, data flow | CMP |
| 08 | [Architecture Decision Records](08-ARCHITECTURE-DECISION-RECORDS.md) + [`adr/`](adr/) | Which decisions, and why | ADR |
| 09 | [Technology Stack](09-TECHNOLOGY-STACK.md) | Every technology, version, alternative and cost | — |
| 10 | [Database Design](10-DATABASE-DESIGN.md) | Schemas, constraints, indexes, retention, transactions, races | ENT, ERP, TX, INV, RC |
| 11 | [API Specification](11-API-SPECIFICATION.md) | The ops-api contract, standards and error codes | API, MGMT |
| 12 | [Integration Design](12-INTEGRATION-DESIGN.md) | Salesforce configuration and mappings; mock ERP contract; queues and messages | INT, ERPAPI, ERPADM, QUE, MSG |
| 13 | [Business Logic and Workflows](13-BUSINESS-LOGIC-AND-WORKFLOWS.md) | Workflows, state machines, lock order, error classes, sequence diagrams | WF, CR |
| 14 | [Security Architecture](14-SECURITY-ARCHITECTURE.md) | Authentication, authorisation, secrets, network, data protection, STRIDE | THR, SEC-A |
| 15 | [Scalability and Reliability](15-SCALABILITY-AND-RELIABILITY.md) | Org ceilings, scale tiers, latency budgets, SLOs, FMEA | SLO, FM |
| 16 | [Observability and Operations](16-OBSERVABILITY-AND-OPERATIONS.md) | Logs, metrics, health, alarms, runbooks, dashboards | ALR, RB |
| 17 | [Testing Strategy](17-TESTING-STRATEGY.md) | Test levels, failure catalogue with proofs, gates, evidence | FC, TS, NT |
| 18 | [Project Structure and Standards](18-PROJECT-STRUCTURE-AND-STANDARDS.md) | Repository layout, packages, naming, coding, Git, review | — |
| 19 | [Infrastructure and Deployment](19-INFRASTRUCTURE-AND-DEPLOYMENT.md) | Environments, Terraform, configuration, setup order, CI/CD, rollback | — |
| 20 | [Implementation Roadmap](20-IMPLEMENTATION-ROADMAP.md) | Slices, milestones, tasks, estimates | S, M, E, T |
| 21 | [Risks and Future Roadmap](21-RISK-REGISTER-AND-FUTURE-ROADMAP.md) | Risks, limitations, trade-offs, what could come next | RSK, LIM, TO |
| 22 | [Assumptions and Open Questions](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md) | What was assumed, and where the design departs from the brief | ASM, OQ, DEV |
| 23 | [Requirements Traceability](23-REQUIREMENTS-TRACEABILITY.md) | Requirement → component → workflow → entity → test → task | — |
| 24 | [Glossary](24-GLOSSARY.md) | Terms, abbreviations, ID prefixes | — |

| Other files | Purpose |
|---|---|
| [`how-to-run.md`](how-to-run.md) | Build, test and run at every level, from unit tests to AWS |
| [`demo-script.md`](demo-script.md) | The eight-scenario demo on AWS and a Salesforce org |
| [`scenario-test-guide.md`](scenario-test-guide.md) | All twelve scenarios against the backend alone: commands and expected outcomes |
| [`evidence/`](evidence/) | Measured results: failure-case runs, load, security, restore drill, demo |
| [`console/`](console/C00-CONSOLE-INDEX.md) | Design of the interactive console (C00–C11, ADR-0021–0024). Slices CS1–CS3 are built; CS4–CS6 are not |

## 3. Conventions

| Convention | Meaning |
|---|---|
| "The brief" | The short written brief the project started from ([22](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md)) |
| `[E §x]` `[D]` `[X]` `[Q]` | Requirement origin: explicit in the brief, derived, recommended enhancement, open question |
| *(proposed)* | A target or default, not a measurement |
| IDs | Defined once, linked elsewhere; prefixes in [24 §3](24-GLOSSARY.md#3-id-prefixes) |
| Money and time | Integer paise with INR; times stored in UTC, shown with IST where people read them |
| Data | Synthetic only (Northwind Traders worked example) |
