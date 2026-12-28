# C11 · Console Risks, Assumptions and Open Questions

**Status:** Proposed · v0.1.1 · 17 Dec 2026
**Owner role:** Engineering manager with the architect · **Source of truth for:** console risks (CRSK), assumptions (CASM) and open questions (COQ)
**Related:** [C10 roadmap](C10-CONSOLE-ROADMAP.md) · [C06 security](C06-CONSOLE-SECURITY.md) · [21 hub risks](../21-RISK-REGISTER-AND-FUTURE-ROADMAP.md) · [22 hub assumptions](../22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md)

**the owner’s local decisions · 17 Dec 2026.** COQ-01–03 use presenter-only Salesforce OAuth with PKCE and the TypeScript gateway. COQ-11 permits only owned, bounded rules in an isolated ERP. COQ-13 permits REPAIR charges with rolling storage. Keep AWS active and Salesforce read-only. These decisions supersede the local blocking labels in the original review below.

## 1. How to use this register

Likelihood and impact are 1 (low) to 3 (high); score = L × I. A risk scoring 6 or more has an owner and a mitigation task. Questions marked **blocking** must be answered at CM0.

## 2. Risks

| ID | Risk | L | I | Score | Mitigation | Owner · task |
|---|---|---|---|---|---|---|
| CRSK-01 | The console overstates what happened (animation drawn ahead of or without data) and a reviewer catches it | 2 | 3 | 6 | Bindings table and CTS-020–023; motion only on real transitions; recorded content labelled | Owner · CT-3.2 |
| CRSK-02 | The demo host runs out of memory with a fourth container | 2 | 3 | 6 | 192 MB limit; measure in CT-6.4; COQ-07 options | The owner · CT-6.4 |
| CRSK-03 | Role checks or actions exhaust org allowance and block both apps | 2 | 3 | 6 | Shared governor, rolling cap, preflight budget and no bypass. Revalidate once per session interval across tabs. | Architect · CT-1.9 |
| CRSK-04 | The second token issuer weakens the ops-api's security | 1 | 3 | 3 | Same claim rules, 2-minute tokens, key in SSM, issuer off by config, audit by issuer, ZAP | The owner · CT-1.3 |
| CRSK-05 | Timing-dependent outcomes are missed | 2 | 2 | 4 | Mark inconclusive, show observed evidence, use isolated or recorded proof for deterministic instruction | QA · CT-5.5 |
| CRSK-06 | The demo timing preset is mistaken for production behaviour | 2 | 2 | 4 | Banner with values; scenario texts state the defaults | Owner · CT-5.4 |
| CRSK-07 | Two apps duplicate business logic or depend on Playground | 2 | 3 | 6 | Route import tests and CM1 independent journeys. Keep business rules upstream and native LWC intact. | Architect · CT-1.7, CT-1.8 |
| CRSK-08 | A second technology stack (Node, npm) adds maintenance and supply-chain risk | 2 | 2 | 4 | Few runtime dependencies; Dependabot; Trivy; lockfile; ADR-0021 states the trade-off | Owner · CT-1.1 |
| CRSK-09 | Developer Edition limits block guest access (2 Salesforce user licences) | 3 | 1 | 3 | v1 is presenter-only; COQ-01 | The owner · CM0 |
| CRSK-10 | A recorded proof gets out of date after a hub change | 2 | 1 | 2 | Proofs carry the commit; re-record when the proving test changes | Owner · CT-4.7 |
| CRSK-11 | The ops-api's 60-reads-a-minute limit makes the live view feel slow | 2 | 2 | 4 | 2 s on the focused trace; paced playback; budget table; a raised per-principal limit would be a hub change (not planned) | Owner · CT-3.1 |
| CRSK-12 | Local mode with the real org conflicts with a running AWS hub (two listeners) | 2 | 2 | 4 | CASM-01; the console shows the hub's listener state; runbook note | Owner |
| CRSK-13 | Cleanup removes external changes or leaves global effects | 2 | 3 | 6 | Single owner, original expiry, guarded reset and independent teardown. Block uncertain changes. | Architect · CT-4.0 |
| CRSK-14 | Pub/Sub latency in the org makes Salesforce-started flows look slow | 1 | 1 | 1 | Show real times; the AWS run saw seconds, not minutes | — |
| CRSK-15 | Salesforce changes the External Client App or OAuth behaviour | 1 | 2 | 2 | openid-client; org run in every milestone | Owner |
| CRSK-16 | New stack and quota design take longer | 2 | 2 | 4 | Provisional 36 h contingency. Re-estimate after verified login, order and shipment. | Engineering · CT-2.7 |

## 3. Assumptions

| ID | Assumption | If wrong |
|---|---|---|
| CASM-01 | Only one hub is subscribed to the org at a time (local or AWS, not both) | Events split between hubs; the console would show half the story. Stop one hub |
| CASM-02 | Available reads can support the C04 evidence map within budget | Flag unknown and propose separately reviewed instrumentation where needed |
| CASM-03 | The mock ERP fault types work as [12 §3](../12-INTEGRATION-DESIGN.md#3-erp-integration-mock-erp-contract) documents, including `COMMIT_THEN_DROP` (FC-33) | SIM-06 falls back to a recorded proof |
| CASM-04 | Org supports verified `openid api` flow and tagged edits propagate | Block affected capability and revisit COQ-03 or COQ-13. Never bypass governor or echo policy. |
| CASM-05 | Developer Edition API allocation is about 15,000 calls a day, as the governor reads it | Adjust the org cap |
| CASM-06 | Node's active LTS line and the chosen libraries run on linux/arm64 in a distroless image | Use the slim Debian image |
| CASM-07 | Caddy streams SSE with `flush_interval -1` through its reverse proxy | Use long polling for the stream |
| CASM-08 | The hub's per-principal limit keys on `sub` + actor ID, so the observer has its own bucket ([11 §2.7](../11-API-SPECIFICATION.md#27-rate-limits)) | The observer and users would share a budget; lower the observer to 30 reads/min |
| CASM-09 | The audit log can record an issuer without a schema change (details JSON) | A column would be a data-model change needing approval |
| CASM-10 | A saga is fast enough (seconds) that paced playback is the right default | Default to real time |
| CASM-11 | The owner is the only presenter in v1 | Multi-presenter needs a guest model |
| CASM-12 | Toxiproxy can sit between the hub and ElasticMQ, PostgreSQL and the mock ERP in local Compose with only address overrides | SIM-15–17 become recorded proofs |
| CASM-13 | The hub's resync (API-07) against the WireMock org stubs produces ERP commands in CI | CI e2e covers fewer command paths; the org runs cover them |
| CASM-14 | The 2 GiB demo host has about 150 MB headroom for the console | COQ-07 |

## 4. Open questions

| ID | Question | Options | Recommendation | Blocking? |
|---|---|---|---|---|
| COQ-01 | Who may use the console? | (A) presenter only, signed in with Salesforce; (B) A + invited guests with a console-only login acting through a service user, capped; (C) A + public watch-only page of a presenter's session | **A** for v1; B or C later as their own decision | **blocking** |
| COQ-02 | Language of the BFF | (A) TypeScript on Node, same as the web app, ≈ 100–160 MB; (B) Java 21 Spring Boot, same as the hub, ≈ 300–400 MB, likely needs a bigger instance | **A** ([ADR-0021](../adr/0021-console-spa-and-bff.md)) | **blocking** |
| COQ-03 | How should presenters sign in? | Salesforce OAuth and OIDC with PKCE, or revisit identity design | Salesforce with custom permissions, bounded revalidation and no refresh grant (ADR-0022) | **blocking** |
| COQ-04 | An offline Salesforce simulator (fake Pub/Sub + REST container) so the console works with no org? | (A) not in v1; (B) add as CS7 (≈ 12 h *(estimate)*) | **A** | no |
| COQ-05 | Lab tier scope | (A) Toxiproxy cuts to SQS, PostgreSQL, ERP, local only; (B) also a hub restart button through the Docker API, local only; (C) no lab tier | **A**: B needs the Docker socket inside a web-facing container | no |
| COQ-06 | Demo timing preset values and use on AWS | (A) as C03 §7, local default, AWS only by the owner's SSM change per demo day; (B) always on in demo | **A** | no |
| COQ-07 | If memory is short on AWS | (A) lower the mock ERP limit after measuring; (B) t4g.medium (≈ US$0.40/day more); (C) run the console only locally | Measure first (CT-6.4), then A | no |
| COQ-08 | Versioning | (A) a MINOR per console slice (1.1.0 … 1.6.0), PATCH per task; (B) MINOR per task as the hub did | **A** | no |
| COQ-09 | Keep the LWC Sync Monitor as the operator tool and the console as the demonstration tool | (A) yes; (B) console replaces it | **A** | no |
| COQ-10 | Daily cap for the console's own org calls | 500 / **1,000** / 2,000 | 1,000 | no |
| COQ-11 | Approve targeted ERP rule deletion and the isolation gate? | Approve CHG-04 or omit affected live controls | Require targeted deletion, never global cleanup. Absent independent expiry, disable temporary global experiments. | **blocks affected controls** |
| COQ-12 | Where does the primary demo run? | (A) laptop (local mode with the org), AWS only for release evidence; (B) AWS stack kept up for demos | **A**: no daily cost, lab tier available | no |
| COQ-13 | Approve governed delegated Salesforce access? | CHG-10 permit and feedback with durable per-org cap, or redesign delegation before build | Require CHG-10, review lane policy, storage and private trust separately. Shared validation can interrupt ERP during a Hub outage. | **blocking** |
