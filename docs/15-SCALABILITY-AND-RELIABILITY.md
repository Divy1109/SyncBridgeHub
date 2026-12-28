# 15 · Scalability and Reliability

**Status:** v0.1.0 · 12 Dec 2026
**Owner role:** Site reliability engineer with the principal architect · **Source of truth for:** capacity model and ceilings, scale tiers, latency budgets, SLOs, failure-mode analysis, degradation modes, back-pressure
**Related:** [05 §5 NFRs](05-PRODUCT-REQUIREMENTS.md) · [ADR-0011](adr/0011-api-governor-postgres-token-bucket.md) · [ADR-0013](adr/0013-aws-deployment-topology.md) · [16 operations](16-OBSERVABILITY-AND-OPERATIONS.md) · [17 testing](17-TESTING-STRATEGY.md)

All numbers are **design estimates**; Slice S7 replaces them with measurements (brief: "Report only numbers you measure").

## 1. The ceiling is the Salesforce org, not the JVM

The brief's "honest note" drives the design: past a point, scaling the Java side is pointless because the org's limits cap throughput.

| Allocation (Developer Edition, to verify in the org) | Value | What consumes it |
|---|---|---|
| Event deliveries (CDC + high-volume platform events), rolling 24 h | 10,000 | Every delivered event to every subscriber, **including echoes of the hub's own writes** |
| CDC entity selections | 5 | Account, Opportunity (2 used) |
| Event retention | 72 h | Replay window |
| API requests, rolling 24 h | ~15,000 | REST, Composite, Bulk control calls — shared with every other client of the org |

### 1.1 Cost of one order (worked example)
| Item | Event deliveries | API calls |
|---|---|---|
| Closed Won update (one CDC Opportunity event; Apex set `PENDING` in the same update) | 1 | 0 |
| `SB_Order_Submitted__e` | 1 | 0 |
| S1 writes `Account.SB_ERP_Customer_Id__c` (first order only) → CDC Account echo | 1 | 1/200 (batched) |
| S5 write-back → CDC Opportunity echo | 1 | 1/200 |
| Status updates PICKING, SHIPPED, DELIVERED → 3 echoes | 3 | 3/200 |
| **Total** | **≈ 7** | **≈ 0.03 (batched) to 5 (unbatched worst case)** |

So the delivery allocation, not API calls, limits orders: ≈ 10,000 / 7 ≈ **1,400 orders per day** if nothing else is subscribed, before address and master-data traffic. Echo deliveries are ~70% of the cost; reducing them is the first lever at scale (§2, tier 100k).

### 1.2 Hub resource model (Topology A, t4g.small: 2 vCPU, 2 GB)
| Container | Memory limit | JVM heap | Notes |
|---|---|---|---|
| hub (`all`) | 1,024 MB | `-Xmx640m`, virtual threads | Hikari: 10 connections total across roles |
| mock-erp | 512 MB | `-Xmx320m` | 5 connections |
| caddy | 128 MB | — | |
| OS + Docker | ~350 MB | — | |

PostgreSQL `db.t4g.micro` (2 vCPU burstable, 1 GB): ≤ 20 application connections in total; CPU credits watched (alarm on `CPUCreditBalance` < 20).

## 2. Scale tiers (brief §2.9, made concrete)

| Tier | Load | Architecture | Changes from the baseline | Trigger to move |
|---|---|---|---|---|
| T1 · 10,000 records (design point) | ≤ 10,000 deliveries/day, ≤ 200 orders/day | Topology A: one hub (`all`), one micro RDS, SQS, no Redis | — | — |
| T2 · 100,000 records | Requires a production org allocation (Enterprise Edition or add-ons) | Topology B: listener ×1 (leader), workers ×n across FIFO groups, reconciler on a read replica, Bulk API 2.0 for backfills, inbox partitioned by month, Redis for governor if lock waits > 5% | Echo reduction (CDC custom channel with filters, or moving hub-written status fields to a child object not selected for CDC — to evaluate), per-entity channels, `db.t4g.medium` + Multi-AZ | Delivery usage > 70% of allocation for 7 days; inbox p95 lag > 60 s |
| T3 · 1,000,000 records | Allocation-bound | Bulk-first writes, per-tenant queues, archive inbox/outbox to S3, consider Kinesis/MSK only if event rates demand it (brief) | Separate databases per role group; event deduplication at the edge of the hub | Org limits renegotiated |

## 3. Horizontal scaling by role (Topology B)

| Role | Scales? | How it stays correct with n instances |
|---|---|---|
| listener | No (exactly one active) | Lease + fencing (CR-01); standby takes over within ≤ 30 s |
| consumer: InboxProcessor | Yes | Head-of-key claims with `SKIP LOCKED` (CR-02) |
| consumer: ERP command/event consumers | Yes, up to the number of active FIFO groups | SQS FIFO group semantics (CR-04); ERP bulkhead per instance (10) → total ERP concurrency = 10 × n, so the ERP's own limits cap n |
| relay | Yes | Head-of-group claims (CR-03) |
| writer | Yes | Per-key `IN_FLIGHT` exclusion (CR-05); governor shared in the database |
| reconciler | No (lease) | Read replica for heavy reads |
| ops-api | Yes | Stateless; per-instance rate limits |

## 4. Latency budgets

### 4.1 NFR-06: Closed Won → ERP order confirmed (p95 ≤ 30 s, ERP healthy)
| Segment | Budget | Typical (estimate) |
|---|---|---|
| Apex commit → Pub/Sub delivery to listener | 5 s | 1–3 s |
| Listener batch → inbox commit | 0.5 s | 0.05 s |
| Processor poll + saga start | 0.5 s | 0.25 s |
| 4 commands × (relay poll 0.25 s + SQS 0.1 s + ERP call 0.5 s + outcome commit 0.05 s) | 8 s | 3.6 s |
| **ERP confirmation reached** | **≤ 14 s** | ~5–7 s |
| S5 write-back: writer wait (≤ 0.5 s) + governor + Composite call (≤ 2 s) | 4 s | 1.5 s |
| **Salesforce shows `SYNCED`** | **≤ 18 s** | ~7–9 s |
Margin to 30 s covers one in-call retry per step.

### 4.2 NFR-07: ERP status change → Salesforce (p95 ≤ 60 s)
ERP outbox relay (≤ 1 s) → SQS → event consumer → inbox (≤ 1 s) → processor (≤ 0.5 s) → writer batch (≤ 5 s under load) → Composite (≤ 2 s): budget ≤ 15 s, typical ~3–5 s; the 60 s target leaves room for governor `LIVE_ONLY` queuing.

## 5. Service level objectives (proposed, measured from Slice S7)

| ID | SLI | SLO | Window | Source |
|---|---|---|---|---|
| SLO-01 | Orders reaching `SYNCED` or `FAILED` within 2 min of Closed Won | 99% | 7 days | Saga timestamps |
| SLO-02 | ERP status visible in Salesforce within 60 s | 95% | 7 days | Event `occurredAt` vs write `completed_at` |
| SLO-03 | Listener lag < 5 min | 99% of minutes | 30 days | Lag metric |
| SLO-04 | Reconciliation completes successfully | Every day | 30 days | Run status |
| SLO-05 | ops-api successful responses (non-5xx) | 99.5% | 30 days | Edge logs |
| SLO-06 | Zero unacknowledged duplicates (duplicate ERP orders, double reservations) | 100% | Always | Reconciliation + chaos tests |

## 6. Failure mode and effects analysis

| ID | Failure | Effect | Detection | Automatic response | Recovery / RTO | Data loss |
|---|---|---|---|---|---|---|
| FM-01 | Hub process crash (`kill -9`) | In-flight work pauses | Health check; lease expiry | Compose/ECS restart; leases expire (30 s); SQS redelivers after visibility; inbox/outbox claims expire | ≤ 2 min | None (RPO 0 for committed state) |
| FM-02 | EC2 instance loss (Topology A) | Everything stops; Salesforce events accumulate | Route/health alarm, SNS | — | Re-run `terraform apply` + deploy: ≤ 30 min; listener resumes from checkpoint within 72 h | None if back within 72 h; beyond → backfill |
| FM-03 | RDS unavailable | All roles stop making progress | Readiness `DOWN`, DB connection errors | Listener stops requesting (no ack), consumers do not delete SQS messages, relay idle | RDS recovery (single-AZ: minutes to restore) | None |
| FM-04 | ERP down or slow | Orders wait | Circuit OPEN audit event, alarm | Breaker stops polling; SQS buffers (14 days) | Automatic on ERP recovery | None |
| FM-05 | SQS regional issue | Commands not published | Relay errors, outbox age alarm | Outbox keeps rows; ERP outbox keeps events | Automatic | None |
| FM-06 | Pub/Sub API unavailable | No new Salesforce events | Reconnect counter, lag alarm | Exponential reconnect | Automatic; gap procedure if > 72 h | None within 72 h |
| FM-07 | Salesforce API allocation exhausted | Writes and reads stop | Governor `LIMIT_PAUSED`, alarm | Pause 15 min, LIVE first on resume | Automatic | None (write queue) |
| FM-08 | Salesforce token failures (`invalid_grant`) | All Salesforce calls stop | Token mint metric, alarm | Retry 3× | Manual fix (certificate, ECA policy) RB-09 | None |
| FM-09 | Poison event / message | One record blocked | Quarantine/DLQ alarm | Quarantine/DLQ isolates | Operator retry/skip/replay | None |
| FM-10 | Hub bug writes wrong values | Bad data in one system | Reconciliation diffs, conflict spikes | — | Pause flows (WF-13), fix, resync/repair | Possible; detectable |
| FM-11 | Listener leader stuck but lease renewing (e.g. stream hung) | Lag grows | Lag alarm (no events for 15 min while others flow) | Stream idle timeout 5 min → reconnect | Automatic | None |
| FM-12 | Clock skew between ERP and Salesforce | LWW misjudges order | Skew metric | Skew tolerance escalates to manual review | Operator | None |
| FM-13 | Certificate expiry (Let's Encrypt, signing) | LWC console fails | Expiry alarm | Caddy auto-renews | RB-10 | None |
| FM-14 | Disk full on EC2 (logs, images) | Containers fail | CloudWatch agent disk metric (optional), Docker log rotation | Log rotation 10 MB × 3 | Prune images | None |

## 7. Back-pressure and load shedding

| Pressure | Mechanism | Where it waits |
|---|---|---|
| Salesforce sends faster than the hub processes | Pull-based flow control (request 100 after commit) | Salesforce (72 h) |
| Inbox processing slower than receipt | Two-phase inbox | `inbox_event` (`RECEIVED`) |
| ERP slower than command rate | Bulkhead, circuit breaker, SQS | SQS (14 days) |
| Salesforce API budget low | Governor lanes and floors; coalescing | `sf_write_request` (`PENDING`) |
| Operator wants to stop a kind of work | Flows (WF-13) | The flow's input store |
| ops-api abuse | Rate limits, body limits | Client (429) |

## 8. Degradation modes (what still works)

| Situation | Still works | Degraded | Stopped |
|---|---|---|---|
| ERP down | Salesforce ingestion, conflict handling, ops console | Orders wait in queue (Salesforce shows `PENDING`) | ERP-bound commands |
| Salesforce API budget exhausted | Ingestion (Pub/Sub deliveries are not API calls), ERP commands | Write-backs delayed | Backfill, repairs |
| Pub/Sub down | ERP → Salesforce updates, ops console | Salesforce changes delayed | New orders (until reconnect) |
| Database down | Nothing makes progress; Salesforce and SQS buffer | — | All processing (by design: no unsafe progress) |
| ops-api/edge down | All synchronisation | Visibility | Console actions |

## 9. Reliability practices
- Every background loop has a heartbeat metric and an alarm when it stops (relay, writer, processor, sweeper, reconciler).
- Restart safety is a tested property: every workflow is resumable from database state (FM-01), proven by the crash tests in [17 §4](17-TESTING-STRATEGY.md#4-failure-catalogue-and-proving-tests).
- Graceful shutdown: on SIGTERM, stop claiming, finish in-flight work up to 20 s, release leases, close the gRPC stream after the last commit.
- Retries always have bounded attempts, jittered back-off and a terminal visible state.
- Configuration changes that affect safety (governor share, policies, flows) are audited and reversible.

## 10. Scaling triggers to watch (and the decision each one opens)
| Signal | Threshold | Decision |
|---|---|---|
| Delivery usage | > 70% of allocation for 7 days | Echo reduction; org allocation |
| `api_budget` lock wait | > 5% of acquisitions wait > 10 ms | Redis governor ADR |
| Inbox rows | > 5 million | Monthly partitioning ADR |
| Processing lag p95 | > 60 s for a day | More consumer workers / Topology B |
| ERP latency p95 | > 2 s | Bulkhead and concurrency review with ERP owner |
