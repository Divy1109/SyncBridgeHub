# 01 · Project Overview

**Status:** v0.1.0 · 12 Dec 2026
**Owner role:** Technical product manager · **Source of truth for:** vision, problem, context and product boundaries
**Related:** [05 requirements](05-PRODUCT-REQUIREMENTS.md) · [06 functional spec](06-FUNCTIONAL-SPECIFICATION.md) · [22 assumptions](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md)

## 1. SyncBridge in one paragraph

SyncBridge is a Java 21 / Spring Boot integration hub that keeps a Salesforce org and an external ERP consistent. When an Opportunity is Closed Won, SyncBridge creates the ERP sales order, reserves stock, confirms it and writes the result back to Salesforce; fulfilment status then flows back as the ERP ships. Product and price master data flows from the ERP to Salesforce. Both systems can edit an Account's shipping address, so SyncBridge detects and resolves conflicts. It does all of this while surviving duplicate and out-of-order events, Salesforce API-limit pressure, ERP outages and its own crashes, and it gives integration engineers and support teams a console to see and repair sync state. *(brief §2.1, restated.)*

## 2. Problem statement

Salesforce integrations are where enterprise incidents live (brief §2.1):

| Failure in a naive integration | What the business sees | SyncBridge mechanism |
|---|---|---|
| A retried callout creates a second ERP order | Duplicate shipment and invoice | Idempotent inbox, outbox ID reused as ERP `Idempotency-Key`, one saga per Opportunity |
| Events are lost after Salesforce's 72-hour event retention | Orders that never reach the ERP | Durable checkpoint after the inbox commit, gap detection, backfill by `SystemModstamp`, reconciliation |
| A loop burns the daily API quota | Every integration in the org stops | API governor reading the `Sforce-Limit-Info` header, batching, priority lanes |
| An old event overwrites a newer value | Silent data regression | Per-record ordering (SQS FIFO message groups) and version checks |
| Both sides edit the same address | One edit silently lost | Declarative field-group policies and a manual review queue |
| The ERP is down for an hour | Calls pile up and fail | Circuit breaker, bulkhead, queue backpressure, DLQ with replay |
| Nobody can tell what state a record is in | Support escalations | Correlation ID end to end, ops-api, LWC Sync Monitor |

Most sample integrations are a single REST callout. SyncBridge "treats the failure paths as the product: every hard integration problem has a named mechanism and a test that proves it" (brief §2.2).

## 3. Vision and objectives

**Vision.** A reviewer closes an Opportunity, turns on chaos (duplicates, ERP timeouts, `kill -9` of the hub mid-saga) and still sees exactly one ERP order, a correct status in Salesforce and a clean reconciliation report, in a five-minute demo (brief §2.12).

| Objective | Measure of success | Type |
|---|---|---|
| OBJ-1 Handle every hard integration failure with a named, proven mechanism | Every failure mode in the [failure catalogue](17-TESTING-STRATEGY.md#4-failure-catalogue-and-proving-tests) has a passing proof | Engineering (brief §2.2) |
| OBJ-2 Keep both systems consistent under failure | Zero duplicate ERP orders and zero unreported drift across the chaos suite | Product |
| OBJ-3 Make sync state visible and repairable | An operator can find, explain and repair any stuck item from the LWC console | Product |
| OBJ-4 Stay within free or near-free tiers | AWS demo environment destroyable to ~US$0; Salesforce Developer Edition only | Constraint (brief §0) |
| OBJ-5 Be explainable line by line | Every significant decision has an ADR | Engineering |

## 4. Target users

From the brief: "integration engineers, Salesforce admins and support teams who need to see and repair sync state" (§2.1). Personas and permissions are in [05 §3](05-PRODUCT-REQUIREMENTS.md#3-actors-roles-and-permissions).

## 5. Product boundaries

**In scope (v1).** Opportunity → ERP order saga; fulfilment status back to Salesforce; product and price master ERP → Salesforce; bidirectional Account shipping address with conflict policies; CDC and platform-event ingestion with checkpoints, gap detection and backfill; outbox, SQS FIFO and DLQ; Salesforce API governor; scheduled reconciliation with drift report and repair; ops-api; LWC Sync Monitor; kill switches; AWS deployment by Terraform; mock ERP with chaos controls.

**Out of scope (v1).** A real ERP; multiple Salesforce orgs (multi-tenancy is a documented extension, brief §2.14 Q15); order amendments after confirmation; partial shipments with line-level status; invoices and payments; deletions propagated as hard deletes; Kafka, Lambda, API Gateway (brief §2.3); production use of Developer Edition (brief §0).

**Hard constraints.** Developer Edition storage (5 MB data / 20 MB files) and allocations (documented as 5 CDC entities and 10,000 event deliveries per rolling 24 h, shared across subscribers, [Salesforce CDC allocations](https://developer.salesforce.com/docs/atlas.en-us.change_data_capture.meta/change_data_capture/cdc_allocations_default_allocations.htm)); AWS Free plan credits only for accounts opened after 15 July 2025; synthetic data only (brief §0).

## 6. What the source tells us, by certainty

Full register in [22](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md). Summary:

| Class | Examples |
|---|---|
| **Explicit** in the brief | Components (sf-listener, sync-core, outbox-relay, erp-adapter, sf-writer, reconciler, ops-api); tables; SQS FIFO with `MessageGroupId = recordId`; Resilience4j; JWT bearer flow; SSM; ECS Fargate or one EC2; Terraform; test tools; demo script; no Lambda/API Gateway/Kafka |
| **Inferred** from the description | Echo suppression of the hub's own writes; an ERP customer step before order creation; a Salesforce write queue with coalescing; three-way conflict detection; field groups for the address; a public HTTPS endpoint for Named Credential callouts; retention rules |
| **Recommended enhancements** | Platform-event order intake from Apex; ElasticMQ instead of LocalStack; ArchUnit; Spring Boot 4.2; JdbcClient instead of JPA; correlation trace endpoint |
| **Unresolved** | JPA vs JdbcClient ([OQ-01](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md#oq-01)); domain name for the ops-api; whether the AWS account is on the Free plan; integration user licence availability |

## 7. Differentiators

1. Failure catalogue with a named test per failure, not a feature list.
2. Honest throughput framing: past a point the Salesforce org's allocations cap throughput, not Java (brief §2.9).
3. Reconciliation as the last line of defence, with in-flight exclusion to avoid false positives.
4. One correlation ID from Apex through Java to the ERP and back.
5. Every limitation stated ([21](21-RISK-REGISTER-AND-FUTURE-ROADMAP.md#4-known-limitations-and-deliberate-trade-offs)).
