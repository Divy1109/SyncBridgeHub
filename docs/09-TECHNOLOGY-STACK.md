# 09 · Technology Stack

**Status:** v0.1.1 · 17 Dec 2026
**Owner role:** Principal architect with the DevOps engineer · **Source of truth for:** every technology choice, its target version line, purpose, alternatives, cost and licence; the decision matrices
**Related:** [08 ADRs](08-ARCHITECTURE-DECISION-RECORDS.md) · [07 architecture](07-SYSTEM-ARCHITECTURE.md) · [19 infrastructure](19-INFRASTRUCTURE-AND-DEPLOYMENT.md) · [22 assumptions](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md)

The [local console](../console/README.md) uses React 19, TypeScript 6, Vite 8, TanStack Query 5 and Zod 4. Vitest, Playwright, axe-core, ESLint, Prettier and dependency-cruiser cover browser development. See the [lockfile](../console/package-lock.json) for resolutions. The Vite fixture plugin keeps all synthetic state in memory. The proposed live BFF is separate.

**Approved local console runtime.** Node.js with native TypeScript stripping runs Fastify 5, openid-client 6 and jose 6. The npm workspace lockfile pins versions. See [startup and isolation](../console/LIVE.md).

## 1. Rules for this document

- **Version lines, not pins.** Exact versions are pinned in the build at Slice S1 (task T-1.2, dependency compatibility spike) and copied here then. "Verify" means the line was not confirmed against a release page during design.
- Facts checked on the web during design (December 2026) are marked [verified]. Everything else is a design-time expectation.
- brief alignment: **=** as the brief; **≈** adapted; **≠** deviation with an ADR; **+** addition.
- Every row gives ten attributes: technology, version line, purpose, why selected, alternatives, trade-offs, cost, licence, maturity/risk, decision reference.

## 2. Runtime platform

| Technology | Version line | Purpose in SyncBridge | Why selected | Alternatives considered | Trade-offs | Cost | Licence | Maturity / risk | Decision · brief |
|---|---|---|---|---|---|---|---|---|---|
| Java (Eclipse Temurin) | 21 LTS | Language and runtime for hub and mock ERP | brief says Java 21; LTS; virtual threads | Java 25 LTS, Java 17 | 21 pins virtual threads in `synchronized` blocks (fixed in 24+) | Free | GPLv2 + Classpath Exception | Mature; upgrade path to 25 | ADR-0016 · = |
| Spring Boot | 4.2.x [verified: 4.2.0 released; 3.5 OSS support ended Jun 2026; 4.0 ends Dec 2026] | Application framework, configuration, actuator, security | Only supported OSS line for the project period | Boot 3.5 (EOL), Quarkus, Micronaut | Ecosystem lag for some libraries; Jackson 3 migration | Free | Apache 2.0 | Mature; new major | ADR-0016 · ≠ ("Spring Boot 3") |
| Spring Framework / Spring Security | 7.x / 7.x (via Boot BOM) | Web MVC, transactions, resource server (JWT) | Comes with Boot 4.2 | — | — | Free | Apache 2.0 | Mature | ADR-0010 · = |
| Virtual threads | JDK 21 feature | Blocking I/O concurrency for HTTP, JDBC, SQS polling | brief names them; simpler than reactive | WebFlux/Reactor | Must still bound concurrency explicitly | Free | — | Mature since JDK 21 | ADR-0016 · = |
| Jackson | 3.x (via Boot BOM) | JSON for APIs, payloads, snapshots | Boot 4 default | Gson | Package rename `tools.jackson` | Free | Apache 2.0 | Mature | — · + |
| Maven | 3.9.x (wrapper) | Build | Multi-module | Gradle | Verbose POMs | Free | Apache 2.0 | Mature | [18](18-PROJECT-STRUCTURE-AND-STANDARDS.md) · + |

## 3. Data and messaging

| Technology | Version line | Purpose | Why selected | Alternatives | Trade-offs | Cost | Licence | Maturity / risk | Decision · brief |
|---|---|---|---|---|---|---|---|---|---|
| PostgreSQL (Amazon RDS) | 17 (RDS `db.t4g.micro`, single-AZ) | Inbox, outbox, sagas, sync map, conflicts, governor, leases, audit; mock ERP database | Row locks, `SKIP LOCKED`, partial indexes, `jsonb` | DynamoDB, Aurora Serverless v2, PostgreSQL 18 | Single instance in demo | ≈ US$12/month + storage | PostgreSQL Licence | Mature | ADR-0005 · = |
| Spring `JdbcClient` | Spring Framework 7 | All persistence | Explicit SQL for queue patterns | Spring Data JPA (brief), jOOQ, Spring Data JDBC | More boilerplate | Free | Apache 2.0 | Mature | ADR-0006 · ≠ (JPA) |
| Flyway (Community) | 11.x or the line Boot 4.2 manages (verify) | Schema migrations | brief | Liquibase | SQL-only migrations (wanted) | Free | Apache 2.0 | Mature | [10](10-DATABASE-DESIGN.md) · = |
| HikariCP | via Boot | Connection pooling, one pool per role group | Boot default | — | — | Free | Apache 2.0 | Mature | — · + |
| Amazon SQS FIFO + DLQ | — | Hub ↔ ERP commands and events | brief; per-group order; no servers | Kafka/MSK, RabbitMQ, SQS standard | Head-of-line blocking per group | Free tier covers demo volume (verify) | AWS service | Mature | ADR-0003 · = |
| Spring Cloud AWS (SQS, Parameter Store) | 4.x (Boot 4 support [verified]; 4.2 compatibility to verify) | `@SqsListener`, SQS template, SSM config import | Idiomatic Spring integration | AWS SDK v2 directly | Release lag behind Boot minors | Free | Apache 2.0 | Mature; version-lag risk | ADR-0003, ADR-0017 · + |
| AWS SDK for Java v2 | 2.x | Underlying SQS/SSM/SNS clients; fallback if Spring Cloud AWS lags | Official SDK | — | — | Free | Apache 2.0 | Mature | — · + |

## 4. Salesforce integration

| Technology | Version line | Purpose | Why selected | Alternatives | Trade-offs | Cost | Licence | Maturity / risk | Decision · brief |
|---|---|---|---|---|---|---|---|---|---|
| Salesforce Developer Edition | Current release | Org with Account, Opportunity, Product2, PricebookEntry, CDC, platform events, Apex, LWC | Free; brief | Trailhead Playground, sandbox | Allocations: 5 CDC entities; 10,000 event deliveries/24 h; ~15,000 API calls/24 h (verify) | Free | Salesforce terms | Limits are the throughput ceiling | [12](12-INTEGRATION-DESIGN.md) · = |
| Salesforce Pub/Sub API (gRPC, Avro) | Current proto from `forcedotcom/pub-sub-api` (pin commit) | Subscribe to CDC and platform events with replay IDs | brief; pull-based flow control; replay | Streaming API (CometD), polling | No official Java SDK: generate stubs from proto | Free (counts against delivery allocation) | Proto: Salesforce terms (verify) | Stable API; Managed subscriptions are Beta [verified] — not used | ADR-0007 · = |
| grpc-java + Apache Avro | grpc 1.x, Avro 1.12.x | gRPC client stubs, Avro decoding with schema cache | Required by Pub/Sub API | — | Native transport dependencies | Free | Apache 2.0 | Mature | — · = |
| Salesforce REST API, Composite sObject Collections, Bulk API 2.0 | Latest GA API version at S1 (pin; verify) | Queries, upserts by external ID (≤ 200 records/call), backfill queries | brief | SOAP API | Bulk jobs are asynchronous | Counts against API allocation | — | Mature | ADR-0011 · = |
| External Client App + JWT bearer flow | Current | Hub's OAuth identity | New Connected App creation disabled by default since Spring '26 [verified] | Connected App, client credentials | Manual setup steps | Free | — | Current Salesforce direction | ADR-0009 · ≈ |
| Named Credential + External Credential (JWT protocol) | Current | LWC → ops-api authentication | Platform-native signing; no stored secret in hub | API key header, OAuth to hub | Claim formula support to verify | Free | — | Verify in org (T-6.1) | ADR-0010 · = |
| Apex, platform events, Custom Metadata | Current | Order publisher, kill switch, monitor controller | brief | Flow | Apex test coverage ≥ 75% rule | Free | — | Mature | ADR-0008 · = |
| Lightning Web Components + Jest (`@salesforce/sfdx-lwc-jest`) | Current | Sync Monitor console and record status | brief | Aura, Visualforce | LWC runs in Lightning Locker/LWS sandbox | Free | MIT (lwc-jest) | Mature | [07 §10](07-SYSTEM-ARCHITECTURE.md) · = |
| Salesforce CLI (`sf`) | v2 | Deploy metadata, run Apex tests | Standard | — | — | Free | BSD-3 | Mature | [19](19-INFRASTRUCTURE-AND-DEPLOYMENT.md) · + |

## 5. Resilience, caching, observability

| Technology | Version line | Purpose | Why selected | Alternatives | Trade-offs | Cost | Licence | Maturity / risk | Decision · brief |
|---|---|---|---|---|---|---|---|---|---|
| Resilience4j (`resilience4j-spring-boot4`) | 2.4.x [verified artifact exists] | Circuit breaker, bulkhead, retry, time limiter around the ERP; retry around Salesforce token minting | brief | Spring Retry, Failsafe | Annotation magic hides order of decorators → configure programmatically | Free | Apache 2.0 | Mature | [12 §3](12-INTEGRATION-DESIGN.md#3-erp-integration-mock-erp-contract) · = |
| Caffeine | 3.x | Field policies, schemas, flow states, certificates | brief | Redis, Ehcache | Per-process staleness | Free | Apache 2.0 | Mature | ADR-0019 · = |
| Micrometer + CloudWatch registry | via Boot | Metrics (≤ 30 exported) | brief (CloudWatch) | Prometheus/Grafana | Cost per custom metric | ≈ US$6/month | Apache 2.0 | Mature | ADR-0014 · = |
| Micrometer Tracing (OpenTelemetry bridge) | via Boot | Trace/span IDs in logs, propagation | Standard | Sleuth (retired) | No trace backend in demo | Free | Apache 2.0 | Mature | ADR-0014 · + |
| Spring Boot structured logging (ECS JSON) | Boot 4.2 | JSON logs to CloudWatch | Built-in since Boot 3.4 | Logstash encoder | — | Logs ingestion ≈ cents | Apache 2.0 | Mature | ADR-0014 · + |
| Amazon CloudWatch + SNS | — | Logs, metrics, alarms, dashboard, email alerts | brief | — | Logs Insights is basic | Low | AWS | Mature | [16](16-OBSERVABILITY-AND-OPERATIONS.md) · = |

## 6. Infrastructure and delivery

| Technology | Version line | Purpose | Why selected | Alternatives | Trade-offs | Cost | Licence | Maturity / risk | Decision · brief |
|---|---|---|---|---|---|---|---|---|---|
| Docker + Docker Compose | Engine 27+/Compose v2 (verify) | Local stack, Topology A runtime | brief | Podman | — | Free | Apache 2.0 | Mature | ADR-0013 · = |
| Amazon EC2 (t4g.small, AL2023) | — | Topology A host | Cheapest brief option | Fargate, Lightsail | Single host | ≈ US$12/month | AWS | Mature | ADR-0013 · = |
| Caddy | 2.x | TLS termination with automatic Let's Encrypt certificates | Zero-config HTTPS on one host | Nginx + certbot, ALB | Another container | Free | Apache 2.0 | Mature | ADR-0013 · + |
| Amazon ECS Fargate + ALB + ACM | — | Topology B (documented) | brief | EKS | Higher cost | ≈ 3× Topology A (estimate) | AWS | Mature | ADR-0013 · = |
| Amazon ECR | — | Image registry | brief | GHCR | — | Pennies at demo size | AWS | Mature | ADR-0020 · = |
| AWS SSM Parameter Store | Standard tier | Secrets and configuration | brief | Secrets Manager | No automatic rotation | Free | AWS | Mature | ADR-0017 · = |
| Terraform + AWS provider | Terraform ≥ 1.10 (S3 native lock), provider 6.x (verify) | All AWS resources; apply/destroy | brief | OpenTofu (MPL), CDK | BSL 1.1 licence for Terraform | Free | BSL 1.1 (OpenTofu MPL 2.0 as drop-in) | Mature | [19](19-INFRASTRUCTURE-AND-DEPLOYMENT.md) · = |
| GitHub Actions + OIDC | — | CI, manual approved deploys | brief | CodePipeline | Runner limits | Free for public / included minutes for private (verify plan) | — | Mature | ADR-0020 · = |

## 7. Testing and quality

| Technology | Version line | Purpose | Why selected | Alternatives | Trade-offs | Cost | Licence | Maturity / risk | Decision · brief |
|---|---|---|---|---|---|---|---|---|---|
| JUnit 5 (Jupiter), AssertJ, Mockito | via Boot | Unit and integration tests | Standard; brief | TestNG | — | Free | EPL 2.0 / Apache 2.0 / MIT | Mature | [17](17-TESTING-STRATEGY.md) · = |
| jqwik | 1.9.x | Property tests (conflict resolver, governor, ordering) | Shrinks counterexamples | junit-quickcheck | Learning curve | Free | EPL 2.0 | Mature | [17](17-TESTING-STRATEGY.md) · + |
| Testcontainers | 2.x (verify) | PostgreSQL 17, ElasticMQ, WireMock, Toxiproxy, mock-erp, hub containers | brief | Docker Compose in tests | Docker required | Free | MIT | Mature | ADR-0015 · = |
| ElasticMQ | 1.6.x (verify) | SQS FIFO double in tests and local dev | No auth token needed | LocalStack | Fidelity gaps | Free | Apache 2.0 | Mature | ADR-0015 · ≈ (LocalStack) |
| LocalStack | Current, with auth token [verified: required since Mar 2026] | Optional SQS parity job | brief | — | Account and token needed | Free non-commercial tier (verify terms) | Proprietary image terms | Licensing change risk | ADR-0015 · = (optional) |
| WireMock | 3.x | Salesforce REST/OAuth and ERP stubs | brief | MockServer | Stubs need maintenance | Free | Apache 2.0 | Mature | ADR-0015 · = |
| Toxiproxy | 2.x | Latency, timeouts, resets | brief | tc/netem | — | Free | MIT | Mature | ADR-0015 · = |
| In-process gRPC fake (grpc-java testing) | grpc 1.x | Pub/Sub API double | No public emulator exists | Live DE org | Fidelity must be maintained | Free | Apache 2.0 | Custom code | ADR-0015 · + |
| Awaitility | 4.x | Asynchronous assertions | Avoids sleeps | — | — | Free | Apache 2.0 | Mature | — · + |
| ArchUnit | 1.4.x (verify) | Module and layer rules | Enforce ADR-0018 | Spring Modulith | Rule upkeep | Free | Apache 2.0 | Mature | ADR-0018 · + |
| REST Assured / MockMvc | via Boot | ops-api API tests | brief | — | — | Free | Apache 2.0 | Mature | [17](17-TESTING-STRATEGY.md) · = |
| k6 | 1.x (verify) | ops-api load tests | brief | Gatling, JMeter | JavaScript scripts | Free | AGPL-3.0 (tool use only) | Mature | [17](17-TESTING-STRATEGY.md) · = |
| OWASP ZAP baseline | Current | ops-api DAST baseline | brief | Burp | False positives | Free | Apache 2.0 | Mature | [14](14-SECURITY-ARCHITECTURE.md) · = |
| Trivy | Current | Image and IaC scanning | brief | Grype | — | Free | Apache 2.0 | Mature | [14](14-SECURITY-ARCHITECTURE.md) · = |
| OWASP Dependency-Check | Current | Dependency CVEs | brief | Dependabot alerts, Snyk | Needs a free NVD API key for speed (CI secret) | Free | Apache 2.0 | Mature | [14](14-SECURITY-ARCHITECTURE.md) · = |

## 8. Deliberately excluded or deferred

| Technology | Status | Reason |
|---|---|---|
| Kafka / MSK, Kinesis | Excluded | brief: "No Lambda, API Gateway or Kafka on purpose"; Kinesis/MSK only at 1M scale "if event rates demand it" |
| AWS Lambda, API Gateway | Excluded | brief; long-lived gRPC stream |
| Redis | Deferred | brief: optional, "start with Postgres" (ADR-0011, ADR-0019) |
| RabbitMQ | Not used | brief: local-dev alternative only; ElasticMQ serves local dev with the same SQS API |
| Spring Data JPA | Not used by default | ADR-0006 (hybrid fallback documented) |
| Secrets Manager | Not used | ADR-0017 |
| Spring Modulith | Not used | ADR-0018 |

## 9. Decision matrices

Scores 1 (poor) to 5 (excellent); weights in brackets sum to 100; total = Σ(weight × score) / 100.

### 9.1 Messaging between hub and ERP
| Option | Ordering & dedup fit (30) | Cost (20) | Simplicity (20) | brief alignment (15) | Industry fit (15) | **Total** |
|---|:-:|:-:|:-:|:-:|:-:|:-:|
| **SQS FIFO + DLQ** | 5 | 5 | 4 | 5 | 4 | **4.65** |
| Kafka / MSK | 5 | 1 | 2 | 1 | 5 | 3.00 |
| RabbitMQ (Amazon MQ) | 3 | 2 | 3 | 2 | 3 | 2.65 |
| Direct HTTP from saga | 1 | 5 | 4 | 1 | 1 | 2.40 |

### 9.2 Persistence approach
| Option | Explicit locking SQL (30) | Simplicity (20) | Testability (20) | brief alignment (15) | Industry fit (15) | **Total** |
|---|:-:|:-:|:-:|:-:|:-:|:-:|
| **JdbcClient** | 5 | 4 | 5 | 2 | 4 | **4.20** |
| Hybrid (JPA for CRUD aggregates, JdbcClient for queues) | 4 | 3 | 4 | 4 | 5 | 3.95 |
| jOOQ | 5 | 3 | 4 | 1 | 4 | 3.65 |
| Spring Data JPA everywhere | 2 | 4 | 4 | 5 | 4 | 3.55 |

The hybrid scores close to JdbcClient; it is the documented fallback if the owner wants JPA visible (OQ-01).

### 9.3 Deployment topology
| Option | Cost (30) | Simplicity (20) | Security posture (20) | brief alignment (15) | Production signal (15) | **Total** |
|---|:-:|:-:|:-:|:-:|:-:|:-:|
| **A: EC2 + Compose + Caddy + RDS micro** | 5 | 4 | 3 | 5 | 3 | **4.10** |
| B: ECS Fargate + ALB + RDS | 2 | 3 | 5 | 5 | 5 | 3.70 |
| EKS | 1 | 1 | 4 | 1 | 4 | 2.05 |

### 9.4 SQS double for tests
| Option | Fidelity (30) | No-account friction (20) | Speed (20) | brief alignment (15) | CI friendliness (15) | **Total** |
|---|:-:|:-:|:-:|:-:|:-:|:-:|
| **ElasticMQ** | 4 | 5 | 5 | 3 | 5 | **4.40** |
| LocalStack (auth token) | 5 | 2 | 3 | 5 | 3 | 3.70 |
| Mocked SDK client | 1 | 5 | 5 | 1 | 5 | 3.20 |

### 9.5 Governor token store
| Option | Cross-process correctness (30) | Cost (20) | Simplicity (20) | brief alignment (15) | Durability (15) | **Total** |
|---|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL row per lane** | 5 | 5 | 4 | 5 | 5 | **4.80** |
| Redis | 5 | 2 | 3 | 4 | 3 | 3.55 |
| In-memory Resilience4j RateLimiter | 1 | 5 | 5 | 2 | 1 | 2.75 |

## 10. Compatibility checks to run first (Slice S1, T-1.2)

1. Spring Cloud AWS 4.x on Boot 4.2 (SQS listener with manual acknowledgement, Parameter Store import).
2. `resilience4j-spring-boot4` on Boot 4.2.
3. Flyway line managed by Boot 4.2 against PostgreSQL 17.
4. grpc-java + Avro with generated Pub/Sub stubs on Java 21 (TLS to `api.pubsub.salesforce.com:7443`).
5. Testcontainers 2.x modules for PostgreSQL, Toxiproxy; generic containers for ElasticMQ and WireMock.
6. Micrometer CloudWatch registry on Boot 4.2.

Each check records the pinned version, a pass/fail and the fallback taken, here.

### 10.1 Results (T-1.2, 14 Dec 2026, Apple M1 · Docker Desktop 29.10 · JDK 21.0.2)

Run with `./mvnw -pl syncbridge-hub verify -Dit.test='*SpikeIT' -Dtest='*SpikeTest'` → 5 tests, 0 failures (`dev.syncbridge.spike`).

| # | Check | Pinned version | Result | Fallback |
|---|---|---|---|---|
| — | Spring Boot (Framework 7.1.0, Jackson 3.1.8, Tomcat 11.0.27, JUnit 6.1.3) | 4.2.0 | Pass | — |
| 1 | Spring Cloud AWS SQS: `@SqsListener` with `MANUAL` acknowledgement, `SqsTemplate` FIFO send with group and dedup IDs, against ElasticMQ; per-group order kept | 4.2.2 (AWS SDK 2.57.0) | Pass | not needed. Note: 4.3.0 is still a milestone; 4.2.2 auto-configures cleanly on Boot 4.2 |
| 1b | Spring Cloud AWS Parameter Store import | 4.2.2 | Not exercised (needs AWS or LocalStack); auto-configuration loads and is disabled in tests | Load SSM values with AWS SDK v2 at startup if the import fails on the first deploy |
| 2 | `resilience4j-spring-boot4` auto-configuration (`CircuitBreakerRegistry`) | 2.4.0 | Pass | — |
| 3 | Flyway on PostgreSQL 17 (`postgres:17-alpine`) | 12.11.0 (Boot-managed; the design expected 11.x) | Pass | — |
| 4 | grpc-java stubs from the pinned proto (in-process `Subscribe` + `GetSchema`), Avro binary decode | grpc 1.86.0, protobuf 4.33.0, Avro 1.12.2 | Pass | — |
| 5 | Testcontainers 2.x (PostgreSQL module, generic ElasticMQ container); Toxiproxy module resolves | 2.0.5 (Boot-managed) | Pass | — |
| 6 | Micrometer CloudWatch registry constructs on the Boot 4.2 classpath (no AWS call) | 1.18.0 | Pass | — |

Other pins: ArchUnit 1.5.1, jqwik 1.9.3 (the 1.9.x line of §7), WireMock 3.13.2 (standalone jar), Caffeine 3.3.1, Awaitility 4.3.0 (Boot-managed), JSpecify 1.0.1, ElasticMQ image `softwaremill/elasticmq-native:1.6.14`, Toxiproxy image `ghcr.io/shopify/toxiproxy:2.12.0`.
