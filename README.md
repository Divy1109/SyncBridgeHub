# SyncBridge

**A Salesforce ⇄ ERP integration hub where the failure paths are the product.**

Salesforce integrations are where enterprise incidents live: duplicate orders, events lost after the 72-hour replay window, API quota burned by a naive loop, and silent drift between systems. SyncBridge is a Java 21 / Spring Boot hub that turns a Closed Won Opportunity into an ERP sales order with a stock reservation, sends fulfilment status back to Salesforce, keeps product and price master data flowing from the ERP, and resolves concurrent edits to an Account's shipping address. Every hard integration problem has a named mechanism and a proof.

> **Status: complete (v1.1.0, 21 Dec 2026).** Slices S1–S7 are implemented: the hub, the mock ERP, the Apex and LWC Sync Monitor, the Terraform code (applied with OpenTofu) and the deploy workflows, plus the console (CS1–CS3). The eight-scenario [demo](docs/demo-script.md), the load and security tests, a database restore drill and the console's live writes were run on AWS against a real Salesforce Developer Edition org and recorded in [`docs/evidence/`](docs/evidence/). The AWS stack has since been destroyed ([evidence](docs/evidence/aws-destroy-2026-12-21.md)); `deploy.yml` builds it again. Every scenario can still be tested without AWS: see the [scenario test guide](docs/scenario-test-guide.md).

## Interactive console

Use the [live setup](console/LIVE.md) for Salesforce reads, local Hub and ERP APIs and controlled product faults. Open the [live Playground](http://localhost:8095/console/playground) after startup.

### Local fixtures

Run `cd console && npm ci && npm run dev`. Open [Mock ERP](http://127.0.0.1:5173/console/erp) to manage orders and stock, or [SyncBridge Hub](http://127.0.0.1:5173/console/hub) to investigate and recover transactions. [Playground](http://127.0.0.1:5173/console/playground) connects both with a synthetic sales panel. The [console guide](console/README.md) covers the demo, exercises, checks and limits. This local workspace has no connection to the deployed services.

## How it handles failure

| Problem | Mechanism | Proven by |
|---|---|---|
| The same event arrives twice | Idempotent inbox keyed by source and event ID, plus a business-key check | FC-07, FC-08 |
| The hub crashes after sending but before recording | Transactional outbox; the ERP stores responses per Idempotency-Key | FC-01, FC-02 |
| Events for one record arrive out of order | SQS FIFO groups per aggregate; version checks discard stale events | FC-09, FC-22 |
| The hub was down longer than the replay window | Gap detection, backfill by query, resubscribe | FC-11 |
| The ERP is slow or down | Timeouts, retries with the same key, circuit breaker that stops polling, DLQ | FC-04–FC-06, FC-24 |
| Out of stock | Orchestrated saga compensates before the pivot step | FC-19 |
| API quota nearly gone | PostgreSQL token-bucket governor with LIVE / REPAIR / BACKFILL lanes | FC-15 |
| Both systems edit the same address | Field-group policies with three-way comparison and a review queue | FC-20, FC-31 |
| Silent drift | Scheduled reconciliation with a drift report, repair and post-repair verification | TS-012, FC-28, FC-30, FC-35 |
| The ERP did the work but its reply was lost | Retry with the same Idempotency-Key returns the stored result | FC-33 |
| Support needs the whole story of one record | Record timeline ("Sync Passport"): every event across both systems, with attempts and duplicates blocked | TS-027 |

The full failure catalogue is in [docs/17 §4](docs/17-TESTING-STRATEGY.md#4-failure-catalogue-and-proving-tests).

## Architecture in one picture

```mermaid
flowchart LR
    SF["Salesforce org<br/>(CDC, platform event, Apex, LWC)"] -->|Pub/Sub API| HUB
    subgraph HUB["SyncBridge hub (Spring Boot, roles by profile)"]
        L["listener"] --> DB[("PostgreSQL<br/>inbox · saga · outbox")]
        DB --> R["relay"]
        C["consumer"] --> DB
        W["writer + governor"]
        RC["reconciler"]
        OPS["ops-api"]
    end
    R --> Q[["SQS FIFO + DLQ"]] --> C
    C --> ERP["Mock ERP<br/>(Spring Boot + PostgreSQL)"]
    ERP --> Q2[["SQS erp-events"]] --> C
    W --> SF
    RC --> SF & ERP
    SF -. "LWC Sync Monitor (Named Credential)" .-> OPS
```

Details: [docs/07 System Architecture](docs/07-SYSTEM-ARCHITECTURE.md).

## Technology

Java 21 · Spring Boot 4.2 · PostgreSQL 17 (Amazon RDS) · Flyway · Spring JdbcClient · Spring Cloud AWS (SQS FIFO) · Salesforce Pub/Sub API · Resilience4j · Apex, Platform Events, LWC · Testcontainers, ElasticMQ, WireMock, Toxiproxy, jqwik, ArchUnit · Docker · Terraform (OpenTofu) · GitHub Actions with OIDC · AWS (EC2, RDS, SQS, SNS, CloudWatch, SSM, ECR). Choices and alternatives: [docs/09](docs/09-TECHNOLOGY-STACK.md); decisions: [docs/08](docs/08-ARCHITECTURE-DECISION-RECORDS.md).

## Documentation

Start at the [master documentation index](docs/00-MASTER-DOCUMENTATION-INDEX.md). It lists every document, who it is for, and reading paths for a reviewer, an engineer and an operator.

| Quick links | |
|---|---|
| How to build, run, test and deploy | [docs/how-to-run.md](docs/how-to-run.md) |
| Requirements | [docs/05](docs/05-PRODUCT-REQUIREMENTS.md) |
| Use cases and the worked example | [docs/06](docs/06-FUNCTIONAL-SPECIFICATION.md) |
| Open questions and assumptions | [docs/22](docs/22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md) |
| Build plan | [docs/20](docs/20-IMPLEMENTATION-ROADMAP.md) |
| Demo script | [docs/demo-script.md](docs/demo-script.md) |
| Testing every scenario without the console | [docs/scenario-test-guide.md](docs/scenario-test-guide.md) |

## Quick start

Prerequisites: JDK 21 and Docker (Node only for the LWC tests).

```bash
./mvnw verify
```

That runs everything that needs no account: 155 hub unit tests, 208 hub integration tests (PostgreSQL, ElasticMQ, WireMock and Toxiproxy in Testcontainers; the Pub/Sub API through an in-process gRPC fake) and 29 mock ERP tests (last full run 28 Dec 2026). About 8–10 minutes on an M1 laptop.

To run the whole system locally (PostgreSQL, ElasticMQ, WireMock as Salesforce, the mock ERP and the hub):

```bash
cp .env.example .env    # then fill in test-only passwords
./mvnw -DskipTests package
docker compose --env-file .env -f deploy/compose/compose.yaml -f deploy/compose/compose.local.yaml up --build
```

The ops-api accepts tokens signed with your own test key in profile `local-auth`. Run `scripts/ops-token.sh sb-operator <key.pem>` and see [docs/19 §11](docs/19-INFRASTRUCTURE-AND-DEPLOYMENT.md#11-local-development). The LWC tests run with `npm ci && npm test` in `salesforce/`.

## Measured results

### On AWS with a real Salesforce org

Topology A: one t4g.small host running the hub, the mock ERP and Caddy; RDS PostgreSQL 17 on db.t4g.micro; SQS FIFO; ap-south-1. A Salesforce Developer Edition org, 17 Dec 2026.

| What | Target | Measured on AWS | Evidence |
|---|---|---|---|
| Closed Won → ERP order, saga complete (200 orders in 5 min) | p95 ≤ 30 s (NFR-06) | p95 5.67 s; 200 sagas, 200 distinct ERP orders | [NT-02](docs/evidence/load-aws-2026-12-17.md) |
| ERP status change → Salesforce field (500 changes in 10 s) | p95 ≤ 60 s (NFR-07) | p95 2.12 s; every Opportunity on its last status | [NT-03](docs/evidence/load-aws-2026-12-17.md) |
| ops-api through the Named Credential (one operator, 600 calls) | p95 ≤ 500 ms reads, ≤ 1 s writes | hub p95 26 ms reads, 12.8 ms writes, 0 errors; Salesforce adds about 270 ms per call and 460 ms on a transaction's first call | [NT-04](docs/evidence/load-aws-2026-12-17.md) |
| ZAP baseline against the public endpoint | no FAIL | 0 FAIL, 67 rules passed; TLS 1.3 | [NT-07](docs/evidence/security-aws-2026-12-17.md) |
| Database restore to a point in time | RTO ≤ 30 min | 13 min 20 s for the database; newest restorable point 6 min 14 s old (RPO) | [NT-08](docs/evidence/restore-drill-2026-12-17.md) |
| Demo: eight scenarios, from a won deal to drift repair | no manual database edits | all eight passed; single events synced in 0.2–3.7 s | [demo run](docs/evidence/demo-2026-12-17.md) |

Running against a real org found defects that no fake had shown, each fixed with a new test in the [failure catalogue](docs/17-TESTING-STRATEGY.md#4-failure-catalogue-and-proving-tests):
- The Pub/Sub API sends `changedFields` as bitmaps, so Salesforce edits never reached the ERP (FC-47).
- A Salesforce edit made while the hub wrote the ERP's change was silently overwritten instead of opening a conflict (FC-50).
- Reconciliation read the org's state and country names rather than their codes (FC-51), and would have re-created Opportunities deleted in Salesforce (FC-52).

### Locally

Measured locally on one laptop: hub, database, queues and fakes shared 8 CPUs with no network between them.

| What | Target | Measured (local) | Evidence |
|---|---|---|---|
| Closed Won → ERP order created (200 orders in 5 min) | p95 ≤ 30 s (NFR-06) | p95 0.90 s; one ERP order per Opportunity | [NT-02](docs/evidence/load-2026-12-16.md) |
| ERP status change → Salesforce field (500 events) | p95 ≤ 60 s (NFR-07) | p95 4.3 s, in 2 Composite calls | [NT-03](docs/evidence/load-2026-12-16.md) |
| CDC burst, 5,000 events | zero loss | 0 lost; 1,100 events/s ingested; processing p95 0.53 s | [NT-01](docs/evidence/load-2026-12-16.md) |
| ops-api, 20 operators for 10 min | p95 ≤ 500 ms reads, ≤ 1 s writes, < 1 % errors | reads p95 47 ms, writes p95 51 ms, 0 errors in 8,001 requests | [NT-04](docs/evidence/load-2026-12-16.md) |
| 3 writers sharing a 1,000-call budget | never exceed it | exactly 1,000 calls | [NT-05](docs/evidence/load-2026-12-16.md) |
| ZAP baseline, Trivy (dependencies, images, IaC) | no open HIGH/CRITICAL | none open | [NT-07](docs/evidence/security-2026-12-16.md) |

The load tests found a real defect. When the API budget ran dry, the writer sent one record per call instead of batching. That pushed the order saga's p95 to 41 s and stalled status updates. Fixed: the saga's p95 dropped to 6 s ([FC-37](docs/17-TESTING-STRATEGY.md#4-failure-catalogue-and-proving-tests)). The security run found that the one-shot `migrate` container could not start, which would have broken every deploy ([FC-38](docs/17-TESTING-STRATEGY.md#4-failure-catalogue-and-proving-tests)). The failure-path suites were run three times in a row per milestone ([S4](docs/evidence/S4-M2-fc-runs-20261215.md), [S5](docs/evidence/S5-M3-fc-runs-20261215.md), [S6](docs/evidence/S6-M4-fc-runs-20261215.md), [S7](docs/evidence/S7-M5-fc-runs-20261216.md)).

## Data

All data is synthetic (the "Northwind Traders" demo set).
