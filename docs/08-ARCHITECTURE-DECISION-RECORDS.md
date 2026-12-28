# 08 · Architecture Decision Records

**Status:** v0.1.2 · 17 Dec 2026
**Owner role:** Principal architect · **Source of truth for:** the list of architecture decisions, their status and the ADR format. Each decision's content lives in its own file under [`adr/`](adr/).
**Related:** [07 architecture](07-SYSTEM-ARCHITECTURE.md) · [09 technology stack](09-TECHNOLOGY-STACK.md) · [22 open questions](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md)

## 1. How ADRs work in SyncBridge

- One decision per file, `adr/NNNN-kebab-title.md`, numbered in order of creation and never renumbered.
- An ADR starts as **Proposed**. Accepting it means editing the Status line to `Accepted · <date>`.
- An accepted ADR is not edited to change its decision. A new ADR supersedes it, and both files get the cross-reference (`Superseded by ADR-00NN` / `Supersedes ADR-00MM`).
- Status vocabulary: Proposed → Accepted → (Superseded | Deprecated), or Rejected.
- Each ADR has Context, Problem, Decision, Alternatives, Advantages, Disadvantages, Consequences, Risks and Technical justification.

## 2. ADR index

| ADR | Title | Status | Decides | Main requirements | brief alignment |
|---|---|---|---|---|---|
| [0001](adr/0001-modular-hub-monolith.md) | Modular hub monolith with role profiles | Accepted | One deployable, roles by profile, hand-over only via DB/SQS | NFR-10, NFR-13, NFR-16 | As brief §2.4 |
| [0002](adr/0002-transactional-outbox.md) | Transactional outbox with an ordered relay | Accepted | Outbox in the business transaction; head-of-group claims with `SKIP LOCKED` | FR-20, NFR-01, NFR-03 | As brief, plus head-of-group refinement |
| [0003](adr/0003-sqs-fifo-messaging.md) | SQS FIFO queues with DLQs | Accepted | Four queues, group IDs, dedup IDs, receive counts | FR-20–FR-24 | As brief |
| [0004](adr/0004-orchestrated-saga.md) | Orchestrated order saga with a pivot step | Accepted | Five steps, three compensations, pivot at confirm | FR-16–FR-19 | As brief; ensure-customer step inferred |
| [0005](adr/0005-postgresql-integration-state.md) | PostgreSQL as the single integration state store | Accepted | Schema per module, RDS micro, shared instance with mock ERP | ENT-01–19 | As brief |
| [0006](adr/0006-persistence-jdbcclient.md) | Persistence with JdbcClient (deviation) | Accepted | Explicit SQL instead of Spring Data JPA | FR-02, FR-16, FR-20 | **Deviates** from "Spring Data JPA" |
| [0007](adr/0007-two-phase-inbox.md) | Two-phase inbox | Accepted | Receipt + checkpoint in one txn; processing separately, head-of-key | FR-02, FR-03, FR-06 | As brief, made explicit |
| [0008](adr/0008-order-intake-platform-event.md) | Order intake through an Apex platform event | Accepted | `SB_Order_Submitted__e` with snapshot, publish after commit | FR-16, FR-40 | Enhancement within brief's toolset |
| [0009](adr/0009-salesforce-jwt-bearer-auth.md) | Hub-to-Salesforce JWT bearer flow | Accepted | External Client App, certificate, integration user | FR-01, NFR-11 | As brief (it allows a Connected App or an ECA; ECA chosen) |
| [0010](adr/0010-ops-api-jwt-named-credential.md) | ops-api auth via Salesforce-signed JWT | Accepted | External Credential (JWT), three role principals | FR-31, FR-37 | As brief |
| [0011](adr/0011-api-governor-postgres-token-bucket.md) | API governor with PostgreSQL token bucket | Accepted | Share, lanes, floors, adaptive refill | FR-25–FR-27, NFR-09 | As brief ("start with Postgres") |
| [0012](adr/0012-field-group-conflict-policies.md) | Field-group conflict policies, three-way comparison | Accepted | Policies per field group, base snapshot | FR-11–FR-13 | Extends brief's per-field table |
| [0013](adr/0013-aws-deployment-topology.md) | AWS Topology A deployed, B documented | Accepted | EC2 + Compose + Caddy + RDS micro; ECS design on paper | NFR-10, NFR-15 | As brief §2.10 |
| [0014](adr/0014-observability-cloudwatch.md) | Observability with CloudWatch | Accepted | Structured logs, ≤ 30 exported metrics, correlation IDs, DB timeline | FR-35, NFR-12 | As brief |
| [0015](adr/0015-test-infrastructure.md) | Test infrastructure | Accepted | Testcontainers, ElasticMQ default, LocalStack optional, gRPC fake | NFR-14, NFR-18 | Adapts brief (LocalStack licensing change) |
| [0016](adr/0016-spring-boot-4-java-21.md) | Spring Boot 4.2 on Java 21 | Accepted | Boot 4.2.x, Java 21, virtual threads | NFR-13 | **Deviates** from "Spring Boot 3" (end of support) |
| [0017](adr/0017-ssm-parameter-store.md) | Secrets in SSM Parameter Store | Accepted | Parameter paths, IAM scope, manual rotation | NFR-11 | As brief |
| [0018](adr/0018-module-boundaries-archunit.md) | Module boundaries with ArchUnit | Accepted | Dependency graph and layering tests | NFR-13, NFR-16 | Enhancement |
| [0019](adr/0019-caching-caffeine.md) | Caffeine caching; Redis deferred | Accepted | What is cached and what never is | FR-12, FR-33 | As brief |
| [0020](adr/0020-ci-cd-github-oidc.md) | GitHub Actions with OIDC | Accepted | Workflows, approval gate, OIDC trust | NFR-11 | As brief |
| [0021](adr/0021-console-spa-and-bff.md) | Interactive console: React app + TypeScript BFF in one container | Accepted (local) | Independent ERP and Hub applications share one web build and BFF | CNFR-11, CNFR-13 ([C02](console/C02-CONSOLE-REQUIREMENTS.md)) | Post-1.0 addition |
| [0022](adr/0022-console-authentication.md) | Console authentication: Salesforce sign-in, console-signed hub tokens | Accepted (local) | Verified org identity, separate issuer and governed delegated requests | CFR-01–03 | Post-1.0 addition; extends ADR-0010 |
| [0023](adr/0023-console-live-updates.md) | Console live updates: one observer, Server-Sent Events | Accepted (local) | Bounded polling of the ops-api, pushed to browsers | CNFR-02, CNFR-04 | Post-1.0 addition |
| [0024](adr/0024-console-failure-simulation-boundary.md) | Console failure simulation boundary | Accepted (local) | Existing mechanisms only, local-only lab tier, labelled recorded proofs | CFR-20–29 | Post-1.0 addition |

## 3. Decision history

The 20 baseline ADRs were accepted on 14 Dec 2026, before the build. ADR-0021 to ADR-0024 were added on 17 Dec 2026 for the console. A later change to a decision is an amendment inside its ADR, with the date.

## 4. Decisions deliberately not taken yet (future ADR candidates)

| Candidate | Trigger to decide | Where discussed |
|---|---|---|
| Redis for governor tokens and leases | Lock wait on `api_budget` > 5% at measured load, or > 3 hub processes | ADR-0011, [15](15-SCALABILITY-AND-RELIABILITY.md) |
| Inbox monthly partitioning | Inbox > 5 million rows or purge > 5 minutes | [10](10-DATABASE-DESIGN.md), [15](15-SCALABILITY-AND-RELIABILITY.md) |
| Moving to Topology B | Need for availability > single instance, or a second environment | ADR-0013 |
| Splitting roles into separate services or Maven modules | Independent release cadence needed, or ArchUnit insufficient | ADR-0001, ADR-0018 |
| Order amendment and cancellation from Salesforce | Business request (BR-05, BR-06 are v1 limits) | [21](21-RISK-REGISTER-AND-FUTURE-ROADMAP.md) |
| Java 25 | All dependencies verified; virtual-thread pinning measured | ADR-0016 |
| Archiving inbox/outbox to S3 | Retention beyond 30 days required | [10 §8](10-DATABASE-DESIGN.md#8-data-retention-strategy) |

## 5. ADR template

```markdown
# ADR-NNNN · <Decision as a short statement>

| Field | Value |
|---|---|
| Status | Proposed / Accepted · <date> · <decider> / Superseded by ADR-NNNN / Rejected |
| Date / stage | <date> · <slice> |
| Deciders | <who approves> · drafted by <who> |
| Supersedes / superseded by | … |
| Related | FR-…, NFR-…, ENT-…, docs |

## Context            — facts and forces, with sources
## Problem            — one question the decision answers
## Decision           — what we will do, precise enough to implement and test
## Alternatives considered — table: option, why not chosen
## Advantages
## Disadvantages
## Consequences       — what changes elsewhere because of this
## Risks              — table: risk, mitigation
## Technical justification — why this option wins, in two to four sentences
```
