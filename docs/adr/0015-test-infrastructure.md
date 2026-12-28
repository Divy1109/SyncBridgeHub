# ADR-0015 · Test infrastructure: Testcontainers with PostgreSQL, ElasticMQ, WireMock, Toxiproxy and a fake Pub/Sub server

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | NFR-14, NFR-18 · [17](../17-TESTING-STRATEGY.md) |

## Context
The brief lists "Testcontainers, LocalStack, WireMock, Toxiproxy" as essential and asks for failure tests: kill the hub mid-saga, ERP 500s and timeouts, duplicate and out-of-order delivery, simulated replay-window expiry, SQS outage. Since March 2026 the LocalStack image requires an auth token (a free non-commercial tier exists, but an account is needed) [verified Dec 2026].

## Problem
Which test doubles and containers give realistic failure testing for PostgreSQL, SQS, the Salesforce APIs (REST and gRPC) and the ERP, runnable on a laptop and in GitHub Actions?

## Decision
| Dependency | Test double | Why |
|---|---|---|
| PostgreSQL | Testcontainers `postgres:17` | Same engine and version as RDS; `SKIP LOCKED` and partial indexes behave as in production |
| SQS FIFO | Testcontainers ElasticMQ (`softwaremill/elasticmq-native`) | SQS-compatible API with FIFO queues, dedup and DLQ redrive; no account or token |
| SQS (optional parity run) | LocalStack with `LOCALSTACK_AUTH_TOKEN` | Weekly/manual job only, so the default build needs no token |
| Salesforce REST, Composite, Bulk, OAuth | WireMock (recorded and hand-written stubs, including `Sforce-Limit-Info` headers and limit errors) | Deterministic quota and error scenarios |
| Salesforce Pub/Sub API | In-process gRPC fake implementing the Pub/Sub proto (`Subscribe`, `GetSchema`, `GetTopic`), fed from recorded Avro events | Tests replay IDs, reconnects, invalid-replay errors, bursts |
| ERP | WireMock for adapter unit-integration; real `mock-erp` container for end-to-end | Contract and chaos |
| Network faults | Toxiproxy between hub and ERP, hub and PostgreSQL | Latency, timeouts, connection resets |
| Process crash | Testcontainers-managed hub container killed with `SIGKILL` | "kill -9 mid-saga" from the brief |

Plus: JUnit 5, AssertJ, Mockito (sparingly), jqwik for properties (conflict resolver, governor maths, ordering), Awaitility for asynchronous assertions, ArchUnit (ADR-0018), Apex tests in the Developer Edition org, Jest for LWC, k6 for ops-api load, ZAP baseline, Trivy, OWASP Dependency-Check.

## Alternatives considered
| Option | Why not chosen as default |
|---|---|
| LocalStack as the only SQS double | Needs an auth token since March 2026; adds account management to every developer and CI run |
| Embedded PostgreSQL (zonky) | Fine for repository tests, but Testcontainers is needed anyway for Toxiproxy and ElasticMQ; one mechanism is simpler |
| H2 in PostgreSQL mode | No `SKIP LOCKED` semantics or partial indexes as in PostgreSQL |
| Real Salesforce org in CI | Slow, quota-limited, needs credentials; used only for Apex tests and the manual end-to-end demo |

## Advantages
- Every failure in the catalogue ([17 §4](../17-TESTING-STRATEGY.md#4-failure-catalogue-and-proving-tests)) is reproducible offline.
- No cloud credentials in the default build.

## Disadvantages
- ElasticMQ is not AWS: subtle differences (visibility timing, throughput limits, error codes) can hide bugs → LocalStack parity job and the AWS demo run cover the gap.
- The gRPC fake must be kept faithful to the Pub/Sub API proto (pin proto version).

## Consequences
- Docker is the only prerequisite for integration tests (NFR-18).
- Container reuse is enabled locally to keep the integration suite under 10 minutes *(target)*.

## Risks
| Risk | Mitigation |
|---|---|
| Fake Pub/Sub diverges from the real API | Contract tests against a recorded real session; one manual run against the DE org per slice |
| Flaky timing in asynchronous tests | Awaitility with explicit timeouts; no `Thread.sleep`; deterministic clocks for unit tests |

## Technical justification
The brief's tool list is kept in spirit; ElasticMQ replaces LocalStack only as the default because of the March 2026 licensing change, and LocalStack remains available for parity.
