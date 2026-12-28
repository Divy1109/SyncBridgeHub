# ADR-0014 · Observability: structured logs, Micrometer metrics to CloudWatch, correlation IDs, database-built traces

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | FR-32, FR-35, NFR-05, NFR-12 · API-33 · [16](../16-OBSERVABILITY-AND-OPERATIONS.md) |

## Context
The brief lists "SNS, CloudWatch — alerts and metrics", alarms on "DLQ depth, oldest-message age and listener lag", "PII masked in logs" and the Observer pattern "domain events to metrics".

## Problem
How does an operator answer "is it healthy?", "what happened to record X?" and "why is it slow?" at demo cost?

## Decision
1. **Logs:** Spring Boot structured logging (`logging.structured.format.console=ecs`) to stdout → CloudWatch Logs (`awslogs` driver or ECS log configuration), 14-day retention. Every line carries `correlationId`, `traceId`, `spanId`, `role`, `module` from MDC. PII fields are masked by a log-event processor and by never logging raw payloads above DEBUG.
2. **Correlation ID:** created in Apex for orders (or by the hub at first receipt), stored on inbox, saga, outbox and write rows, propagated as SQS message attribute `correlationId`, HTTP header `X-Correlation-Id`, and returned in every RFC 9457 error.
3. **Metrics:** Micrometer with the CloudWatch registry (namespace `SyncBridge`, 60 s step). A `MeterFilter` allow-list exports at most 30 metrics (each tag combination counts as one metric); the full set is available locally through `/actuator/prometheus` (local profile only).
4. **Tracing:** Micrometer Tracing creates trace and span IDs for logs and propagation. No trace backend in Topology A; the per-record timeline (API-33) is assembled from database rows, which is the operator's real need. AWS X-Ray through an ADOT collector is the documented Topology B option.
5. **Alarms:** CloudWatch alarms → SNS email for the conditions in [16](../16-OBSERVABILITY-AND-OPERATIONS.md) (DLQ depth > 0, oldest message age, listener lag, outbox age, stuck sagas, governor floor, circuit open, 5xx rate).

## Alternatives considered
| Option | Why not chosen |
|---|---|
| Prometheus + Grafana on the instance | Another service to run, secure and back up; CloudWatch is in the brief |
| Amazon Managed Prometheus/Grafana | Cost and setup beyond the demo |
| OpenTelemetry Collector + X-Ray in Topology A | Extra container and cost for traces nobody needs at this volume; kept for Topology B |
| Third-party APM | Cost; not in the brief |

## Advantages
- One place (CloudWatch) for logs, metrics, alarms; email alerts through SNS.
- Correlation IDs make every record traceable across Salesforce, the hub, SQS and the ERP.
- Cost stays bounded by the metric allow-list.

## Disadvantages
- CloudWatch Logs Insights queries are slower and clumsier than a dedicated log stack.
- No distributed trace visualisation in the demo.

## Consequences
- Metric names and the allow-list are a documented contract ([16](../16-OBSERVABILITY-AND-OPERATIONS.md)); adding an exported metric is a reviewed change.
- Tests assert that a correlation ID survives each hop (FR-35).

## Risks
| Risk | Mitigation |
|---|---|
| Metric cardinality explosion (per-record tags) | Allow-list; tags limited to bounded sets (role, flow, lane, queue, outcome) |
| PII leaks into logs | Masking processor + test that scans captured logs for seeded PII strings |

## Technical justification
The brief names CloudWatch and SNS; the allow-list and database-built timeline deliver the operator value at a fraction of the cost of a full tracing stack.
