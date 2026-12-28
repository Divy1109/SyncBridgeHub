# 16 · Observability and Operations

**Status:** v0.1.1 · 14 Dec 2026
**Owner role:** Site reliability engineer · **Source of truth for:** log format, metric catalogue and export allow-list, health checks, alarms (ALR-xx), runbooks (RB-xx), dashboards, incident process
**Related:** [ADR-0014](adr/0014-observability-cloudwatch.md) · [15 reliability](15-SCALABILITY-AND-RELIABILITY.md) · [13 §3 errors](13-BUSINESS-LOGIC-AND-WORKFLOWS.md#3-error-classification-and-propagation) · [11 ops-api](11-API-SPECIFICATION.md)

## 1. Operating model
| Who | Role | Tools |
|---|---|---|
| Owner | Builder, on-call (best effort for the demo), `SB_ADMIN` | SNS email, CloudWatch, LWC console, SSM Session Manager |
| Support analyst persona (Meera) | `SB_VIEWER`: answers "why hasn't my order synced?" | LWC Records and Sagas tabs, API-33 |
| Operator persona | `SB_OPERATOR`: replays, retries, pauses | LWC |

Operational rule: **operators act only through the ops-api** (audited); direct database edits are forbidden except in a declared SEV-1 with an audit note afterwards.

## 2. Logging
| Aspect | Rule |
|---|---|
| Format | JSON (Spring Boot structured logging, ECS layout) to stdout |
| Mandatory fields | `@timestamp`, `log.level`, `message`, `service.name` (`syncbridge-hub`/`mock-erp`), `syncbridge.role`, `syncbridge.module`, `correlationId`, `traceId`, `spanId`, `instanceId`; when relevant `entity`, `entityId` (Salesforce/ERP IDs are not PII), `sagaId`, `commandId`, `inboxEventId` |
| Levels | ERROR: unexpected failures, permanent failures needing a human. WARN: retries exhausted for a step, reconnects, governor state changes, circuit transitions. INFO: lifecycle (start/stop, lease changes), one line per completed saga, ops mutations. DEBUG: payload-level detail, off in AWS |
| Masking | §7 of [14](14-SECURITY-ARCHITECTURE.md); tokens and `Authorization` never logged |
| Volume control | No per-event INFO logs on hot paths; counters instead; sampling for repetitive WARN (first + every 100th) |
| Retention | CloudWatch Logs 14 days; Docker log rotation 10 MB × 3 on the host |
| Groups | `/syncbridge/demo/hub`, `/syncbridge/demo/mock-erp`, `/syncbridge/demo/caddy` |

Useful CloudWatch Logs Insights queries:
```
# Everything for one order
fields @timestamp, syncbridge.role, message | filter correlationId = "0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80" | sort @timestamp asc

# Permanent failures in the last hour by code
filter log.level = "ERROR" and errorClass = "PERMANENT" | stats count() by errorCode | sort count() desc

# Governor transitions
filter message like /governor state/ | fields @timestamp, message
```

## 3. Metrics

### 3.1 Exported to CloudWatch (allow-list, 30 metric series)
| Metric | Type | Tags (series) | Alarm |
|---|---|---|---|
| `syncbridge.listener.lag.seconds` | gauge | channel (3) | ALR-04. How far behind the channel the hub has read: now minus the commit time of the last event stored, or minus the last keep-alive (FC-48); a quiet channel that sends keep-alives stays near 0, a stopped listener grows |
| `syncbridge.inbox.oldest.age.seconds` | gauge | — (1) | ALR-06 |
| `syncbridge.inbox.quarantined` | gauge | — (1) | ALR-05 |
| `syncbridge.inbox.processed` | counter | outcome: PROCESSED, STALE, ECHO, QUARANTINED (4) | — |
| `syncbridge.outbox.oldest.age.seconds` | gauge | — (1) | ALR-07 |
| `syncbridge.dlq.open` | gauge | — (1) | ALR-01 |
| `syncbridge.saga.stuck` | gauge | — (1) | ALR-08 |
| `syncbridge.saga.completed` | counter | outcome: COMPLETED, COMPENSATED, NEEDS_ATTENTION (3) | — |
| `syncbridge.erp.circuit.open` | gauge 0/1 | — (1) | ALR-10 |
| `syncbridge.sf.write.failed` | counter | — (1) | ALR-11 |
| `syncbridge.sf.api.calls` | counter | lane (3) | — |
| `syncbridge.governor.remaining.share.percent` | gauge | — (1) | ALR-09 |
| `syncbridge.governor.limit.paused` | gauge 0/1 | — (1) | ALR-09 (P1) |
| `syncbridge.sf.event.deliveries.used.percent` | gauge (from `/limits`, every 15 min) | — (1) | ALR-20 |
| `syncbridge.recon.last.success.age.hours` | gauge | — (1) | ALR-12 |
| `syncbridge.loops.heartbeat.max.age.seconds` | gauge (max over all loops) | — (1) | ALR-16 |
| `syncbridge.flows.paused.max.age.seconds` | gauge (longest-paused flow; 0 when none) | — (1) | ALR-18 |
| `syncbridge.certificates.min.days.left` | gauge (earliest ops-api signing certificate) | — (1) | ALR-15 |
| `syncbridge.api.requests` | counter | — (1) | ALR-13 (denominator) |
| `syncbridge.api.server.errors` | counter | — (1) | ALR-13 |
| `syncbridge.api.auth.failures` | counter | — (1) | ALR-14 |
| **Total** | | **30** | |

Export mechanics (T-7.1): the `demo` profile turns on Micrometer's CloudWatch registry (60 s step); `MetricsExportConfiguration` keeps only this list, drops every other tag and adds `environment`. A gauge arrives as `<name>.value`, a counter as `<name>.count`; a gauge whose value is unknown (NaN) is not sent, so its alarm sees missing data. The database gauges (listener lag, inbox, outbox, reconciliation, paused flows) are read through the modules' read interfaces and cached for 30 s. Loops beat after every tick and every unit of work inside a drain; the hourly idempotency-key purge does not count.

AWS-provided metrics used without cost: SQS `ApproximateNumberOfMessagesVisible`, `ApproximateAgeOfOldestMessage` (QUE-01–04); RDS `CPUUtilization`, `CPUCreditBalance`, `FreeStorageSpace`, `DatabaseConnections`; EC2 `StatusCheckFailed`.

### 3.2 Local-only metrics (Prometheus endpoint, profile `local`)
`syncbridge.saga.duration.seconds`, `syncbridge.sf.write.oldest.age.seconds` (also in API-01) and `syncbridge.listener.reconnects` (moved off the export list in T-7.1 to keep 30 series), per-step saga timers, ERP latency histograms by operation, Hikari pool usage, cache hit ratios, per-lane token levels, inbox processed by source and entity, relay batch sizes, JVM and virtual-thread pinning (JFR), `syncbridge.conflicts.opened` (counter by entity and group, WF-10), `syncbridge.conflicts.open` (gauge, set after each case change), `syncbridge.inbox.duplicates` (counter by source: deliveries rejected as already stored, FR-43) and `syncbridge.recovery.duration.seconds` (timer by kind `saga_step`, `sf_write`, `inbox`: time from an item's first failed attempt to its eventual success) — used in development, in the Slice S7 load test and in the evidence reports. They stay off the CloudWatch allow-list (ADR-0014's 30-series cap); the same facts reach operators from the database through API-01 and API-36.

## 4. Tracing and correlation
- Correlation ID: created by Apex for orders (or by the hub at first receipt), carried in every table, SQS attribute and HTTP header; returned in error bodies; searchable in the LWC (API-33) and Logs Insights.
- Trace/span IDs from Micrometer Tracing appear in logs and propagate over HTTP and SQS attributes; no trace backend in Topology A (ADR-0014).
- The per-record timeline (API-33) is the primary diagnostic tool; it reads database rows, so it works even when logs have aged out (up to the retention limits).

## 5. Health checks
| Endpoint / indicator | Checks | Used by |
|---|---|---|
| Liveness (MGMT-01) | JVM responsive | Docker/ECS restart |
| Readiness (MGMT-02) | DB reachable; Flyway version as expected; SSM config loaded; per enabled role: listener `ACTIVE` or `STANDBY`; relay/writer/processor loops heartbeating < 60 s | Compose health, ALB target group |
| Salesforce indicator (not part of readiness) | Last token mint OK; last API call OK | API-01 |
| ERP indicator (not part of readiness) | Circuit state | API-01 |

Readiness deliberately excludes Salesforce and the ERP: an external outage must not restart the hub (restarts would not help and would churn leases).

## 6. Alerting

All alarms notify the SNS topic `syncbridge-demo-alerts` (email to the owner; address set in a git-ignored Terraform variables file). Severity: P1 page-worthy (email immediately, re-notify hourly), P2 same day, P3 next working session.

| ID | Condition | Threshold / period | Sev | Runbook |
|---|---|---|---|---|
| ALR-01 | `dlq.open` > 0 | 1 × 5 min | P2 | RB-01 |
| ALR-02 | SQS DLQ visible messages > 0 | 3 × 5 min (ingestor not draining) | P2 | RB-01 |
| ALR-03 | Commands queue oldest message age | > 10 min, 2 × 5 min | P2 | RB-03 / RB-07 |
| ALR-04 | Listener lag (any channel) | warn > 1 h, critical > 12 h (NFR-05) | P2 / P1 | RB-06 |
| ALR-05 | `inbox.quarantined` > 0 | 1 × 5 min | P2 | RB-02 |
| ALR-06 | Inbox oldest `RECEIVED` age | > 5 min, 2 × 5 min | P2 | RB-02 (check flows first) |
| ALR-07 | Outbox oldest unpublished age | > 60 s, 3 × 1 min | P2 | RB-03 |
| ALR-08 | `saga.stuck` > 0 | 1 × 5 min | P2 | RB-04 |
| ALR-09 | Governor remaining share | < 20% (P3); `LIMIT_PAUSED` (P1) | P3 / P1 | RB-08 |
| ALR-10 | ERP circuit open | > 5 min | P2 | RB-07 |
| ALR-11 | Salesforce permanent write failures | > 0 in 15 min | P2 | RB-04 |
| ALR-12 | Reconciliation last success | > 26 h | P2 | RB-14 |
| ALR-13 | ops-api 5xx | > 5% of requests over 5 min (min 20 requests) | P2 | §9 |
| ALR-14 | Auth failures | > 20 in 5 min | P2 (security) | §9 |
| ALR-15 | Certificate expiry: the ops-api signing certificate (metric); the hub's Salesforce certificate by the RB-09 calendar check; TLS renewed by Caddy (ACME) | < 30 days | P3 | RB-09 / RB-10 |
| ALR-16 | Loop heartbeat age | > 120 s | P1 | RB-05 (restart role) |
| ALR-17 | RDS `CPUCreditBalance` < 20 or `FreeStorageSpace` < 2 GB | 2 × 5 min | P2 | §10. A new `db.t4g.micro` starts with no credits and earns about 6 an hour, so this alarm is in ALARM for roughly the first 3 hours after the database is created (first AWS run, 16 Dec 2026); it then clears by itself |
| ALR-18 | Any flow paused | > 2 h | P3 | RB-15 (reminder) |
| ALR-19 | AWS Budgets forecast | > US$20 and > US$30 per month | P3 | RB-15 |
| ALR-20 | Event delivery allocation used | > 70% (P3), > 90% (P2) | P3 / P2 | RB-08 |

## 7. Runbooks

Format: symptom → checks → actions → verify → follow-up. All actions use the LWC or ops-api unless stated.

### RB-01 · DLQ message triage and replay
1. **Symptom:** ALR-01/02. **Check:** DLQ tab → message type, `lastFailureCode`, failures list; correlation timeline (API-33).
2. **Classify:** dependency outage (ERP 5xx/timeouts) → confirm the ERP is healthy (Overview: circuit CLOSED) → **Replay** (API-17) with reason. Data problem (validation, 422) → fix the data at its source (Salesforce or ERP), then **Replay**; if the command is obsolete → admin **Discard** (API-18) with reason and run **Resync** (API-07) for the record.
3. **Verify:** status `REPLAYED` (or `REPLAYED_STALE` with explanation); record timeline shows the outcome.
4. **If ALR-02 persists:** `DlqIngestor` not running → check lease `dlq-ingestor` holder and logs; restart the consumer role.

### RB-02 · Quarantined inbox event
1. **Check:** Records tab → blocked event → `lastErrorCode`, `outcomeNote`, failures.
2. `MAPPING_MISSING` (product without ERP ID) → wait for/force the product sync (resync the Product2) then **Retry** (API-09). `VALIDATION_FAILED` on data → correct in Salesforce (a new event will follow) then **Skip** (API-10) the bad one. `UNKNOWN_SCHEMA_VERSION` → deploy the transformer, then **Retry**. `INTERNAL` → open a bug; **Retry** after the fix.
3. **Verify:** quarantined count back to 0; later events for the record processed.

### RB-03 · Blocked FIFO group or unpublished outbox
1. **Check:** ALR-03/07. Overview → outbox age; commands queue age; DLQ.
2. Relay down (heartbeat) → restart role. SQS errors in relay logs → check IAM/SQS health; rows stay durable.
3. A group's head keeps failing retryably → it will reach the DLQ after 10 receives; if the cause is known to be permanent, fix the data or wait; never delete SQS messages by hand.
4. **Verify:** ages fall below thresholds.

### RB-04 · Stuck saga (`NEEDS_ATTENTION`)
1. **Check:** Sagas tab → `attentionReason`, step log, ERP state (`GET /orders?externalRef=` via the ERP indicator or the saga context).
2. Deadline exceeded while ERP was down → ERP healthy now → **Retry step** (API-13; same command ID, safe).
3. Before pivot and the order should not proceed → **Force compensation** (API-14).
4. After pivot, Salesforce write failed permanently (e.g. validation rule) → fix the Salesforce rule or data → **Retry step** (re-queues S5).
5. **Verify:** saga `COMPLETED` or `COMPENSATED`; Salesforce status updated.

### RB-05 · Stop the listener safely and restart it
Pub/Sub ingestion has no pause flow on purpose ([06 §5](06-FUNCTIONAL-SPECIFICATION.md#5-flows-and-kill-switches)).
1. **Decide** why: maintenance of Salesforce credentials, a listener bug, or a demo of the replay window. Note the time — the 72-hour retention clock starts now.
2. **Topology A:** restart the hub with `SPRING_PROFILES_ACTIVE` without `listener` (Compose override `hub-no-listener`) via SSM Session Manager: `docker compose -f compose.yaml -f compose.no-listener.yaml up -d hub`. **Topology B:** set the `listener` service desired count to 0.
3. **Check:** API-02 shows channels `STOPPED`; checkpoint rows unchanged; ALR-04 will fire after 1 h (expected).
4. **Restart:** start the role again; the leader resubscribes from the stored replay IDs; watch lag fall to < 10 s.
5. **If stopped longer than ~70 hours:** expect the gap procedure (WF-09): verify a backfill run starts, then run a reconciliation (API-26).

### RB-06 · Listener lag or gap detected
1. **Check:** API-02 (state, lag), reconnect counter, token failures.
2. `RECONNECTING` with auth errors → RB-09 checks (certificate, ECA policy, user active).
3. `GAP_DETECTED` → confirm the backfill run (API-04) progresses; when complete, run reconciliation; review diffs.
4. Lag growing while `ACTIVE` → processing is fine but the stream is slow: check delivery allocation (ALR-20) and Salesforce status page.

### RB-07 · ERP outage (circuit open)
1. **Check:** Overview → circuit `OPEN`; mock ERP logs/health; fault rules (ERPADM-02) — during demos chaos may be on purpose.
2. If maintenance is planned → pause `erp-dispatch` (API-20) to stop receive attempts; resume after.
3. Nothing else is needed: commands wait in SQS; sagas resume automatically; deadlines may push sagas to `NEEDS_ATTENTION` → RB-04 after recovery.

### RB-08 · Salesforce API budget or event allocation low
1. **Check:** API-32 lanes and observed usage; who else uses the org (other integrations).
2. Pause `backfill` and `reconciliation-repair` flows if not already limited by `LIVE_ONLY`.
3. If SyncBridge's share is too small for legitimate load and the org has headroom → admin raises the share (API-35) with reason.
4. `LIMIT_PAUSED` → wait for the 15-minute window; confirm the probe call succeeds; check no other client is looping.
5. Event allocation (ALR-20) → reduce echoes (future), avoid bulk data loads during demos.

### RB-09 · Rotate the hub's Salesforce certificate
1. Generate a new key pair and self-signed certificate offline (never on a shared machine); upload the certificate to the External Client App (keep the old one).
2. Put the new private key in `/syncbridge/demo/salesforce/private-key-pem` (SSM, new version).
3. Restart the hub roles; verify token mint metric and API-01 Salesforce indicator.
4. Remove the old certificate from the ECA; record the rotation date (no secret values).

### RB-10 · Rotate the ops-api signing certificate (Salesforce → hub)
1. In Salesforce, create a new self-signed certificate; export its public certificate.
2. Store it as `/syncbridge/demo/opsapi/sf-signing-cert-pem-next`; restart ops-api (it now accepts both).
3. Switch the External Credential to the new certificate; verify the LWC works.
4. Move the new value to the primary parameter, clear `-next`, restart; delete the old certificate in Salesforce.

### RB-11 · Rotate database passwords and the ERP API key
1. For each role: `ALTER ROLE … PASSWORD` via an SSM session to a psql container; update the SSM parameter; restart dependent containers one by one.
2. ERP API key: put the new value; restart mock ERP and hub together (brief 401s are retried).
3. Verify readiness and no auth errors in logs.

### RB-12 · Database restore drill (once in Slice S7)
1. Note the current checkpoint and a recent saga.
2. Restore RDS to a point in time as a new instance; point a hub started without `listener` at it (read-only check) or switch fully in a rehearsal.
3. Start the listener: it resumes from the restored checkpoint (events replay; inbox dedup absorbs repeats).
4. Run reconciliation; record RTO and observed diffs in `docs/evidence/`.

### RB-13 · Conflict backlog
1. Conflicts tab sorted oldest first; resolve each with a reason (API-23).
2. Many conflicts for one field group → review the policy (tolerance, strategy) with the business owner; admin changes it (API-25).

### RB-14 · Reconciliation failed or drift spike
1. **Check:** run `errorCode`; governor state (repairs need the REPAIR lane); ERP read endpoints.
2. Re-run (API-26) once the cause is fixed.
3. Drift spike → inspect diff types: `MISSING_SAGA` (order events missed: check kill switch and listener), `FIELD_MISMATCH` on ERP-owned data (event intake problem), address mismatches (conflicts not resolved).

### RB-15 · Demo reset, teardown and cost check
1. Before a demo: clear fault rules (ERPADM-03), resume all flows, check alarms are quiet, run a reconciliation.
2. After a demo: `destroy.yml` (approved) or keep running with a budget check; confirm only the bootstrap stack (state bucket, OIDC provider, deploy role) remains after destroy.
3. Monthly: AWS Budgets and Cost Explorer review.

## 8. Dashboards
| Dashboard | Widgets |
|---|---|
| CloudWatch `SyncBridge-Overview` | Listener lag per channel; inbox oldest age and quarantined; outbox age; DLQ open + SQS DLQ depth; stuck sagas; saga outcomes; governor share and API calls by lane; event delivery use; circuit state; ops-api errors; RDS CPU credits |
| LWC Overview tab | Same signals from API-01, plus flows and last reconciliation, for Salesforce users |

## 9. Incident management
| Severity | Definition | Response |
|---|---|---|
| SEV-1 | Possible data loss or duplicates (duplicate ERP order, lost order), or all synchronisation stopped > 1 h, or a security incident | Pause affecting flows; preserve evidence (no purges: pause retention by disabling the `reconciler` role's retention job flag); fix; reconcile; post-incident review within 2 days |
| SEV-2 | One flow stopped or backlog growing; alarms P1/P2 | Runbook; fix within the session |
| SEV-3 | Degraded (slow, single record) | Next working session |
| SEV-4 | Cosmetic | Backlog |

Post-incident review template (kept in `docs/incidents/YYYY-MM-DD-<slug>.md`): summary; timeline with correlation IDs; impact (records, orders); detection (which alarm, how late); root cause; what went well/badly; actions with owners; tests added (every incident adds or extends a test in the failure catalogue).

## 10. Routine operations
| Frequency | Task |
|---|---|
| Each work session | Check alarms and LWC Overview; resolve conflicts and DLQ |
| Weekly | Review audit events; Dependabot PRs; certificate expiry dates |
| Monthly | Cost review; Salesforce Login History of the integration user; rotate database passwords every 90 days |
| Per slice | Run the full failure catalogue; update evidence files |
