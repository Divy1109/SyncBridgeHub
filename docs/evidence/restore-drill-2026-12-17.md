# Restore drill RB-12 (NT-08) on AWS · 17 Dec 2026

**Date:** 17 Dec 2026, 07:39–07:57 UTC.

**Environment:**
- **Source:** RDS PostgreSQL 17.9 `syncbridge-demo` (db.t4g.micro, ap-south-1). Automated backups kept 1 day, a free-plan limit. Hub `4163088`.
- **Target:** a temporary instance `syncbridge-demo-drill`, with the same subnet group, security group and parameter group. Private, backups off, tagged `Purpose=restore-drill`.

**Run by:**
- The restore, checkpoints and deletion.
- The comparison script, which reads the two database passwords on the host without printing them.

**Variant:** RB-12 step 2's read-only check. A full switch would have run a second hub against the same SQS queues and Salesforce org while the live hub kept running, so RB-12 steps 3–4 (listener resume, reconciliation on the restored database) were not run on AWS (see Not covered).

## Timeline (UTC)

| Time | What |
|---|---|
| 07:39:42 | RB-12 step 1, live state recorded through the ops API. Account channel checkpoint committed 07:38:11; latest saga `01a282bd-…` (ORDER, COMPLETED 06:43:32) |
| 07:39:52 | `restore-db-instance-to-point-in-time --use-latest-restorable-time` requested |
| 07:44:41 | Instance created |
| 07:50:52 | RDS event: "Restored from DB instance syncbridge-demo to 2026-12-17 07:33:38.0" |
| 07:51:17 | RDS event: instance restarted |
| 07:53:12 | Instance `available` (waiter polling every 30 s) |
| 07:54:17–07:54:29 | Read-only comparison of live and restored databases from the host: counts, newest timestamps, listener checkpoints. No record data was printed |
| 07:54:58 | Deletion of the temporary instance requested (`--skip-final-snapshot --delete-automated-backups`); live instance untouched |
| 07:56:38 | Temporary instance gone (`aws rds wait db-instance-deleted`); only `syncbridge-demo` remains |

## Results

| | Measured | Design (docs/10 §13) |
|---|---|---|
| **Restore point** | 07:33:38, the latest restorable time, **6 min 14 s** before the request | RPO ≤ 5 minutes |
| **Database RTO** | request → `available` **13 min 20 s** | ≤ 30 minutes for a restore plus config change *(proposed)* |

- **RPO:** RDS uploads transaction logs about every 5 minutes, so the latest restorable time trails "now" by up to that much, plus the time until the next upload. The measured 6 min 14 s is slightly above the proposed 5 minutes, and docs/10 now states the measured value. In-flight messages are not lost with it: SQS keeps them 14 days, and Pub/Sub replays 72 h from the restored checkpoint.
- **RTO:** the database alone took 13 min 20 s. Switching the hub means a rollout with a new `DB_HOST`. A whole deploy run (build, migration, rollout) took 3–4 minutes on 17 Dec 2026, so a full restore is estimated at about 17 minutes, inside the proposed 30.

**Comparison of the two databases** (table → live / restored):

| Database | Same on both | Different |
|---|---|---|
| `syncbridge` | `outbox_event` 818, `dlq_message` 1, `saga_instance` 202 (newest 06:43:32), `saga_step_log` 1,010, `sync_record` 203, `conflict_case` 2, `sf_write_request` 852, `reconciliation_run` 4, `reconciliation_diff` 8, `audit_event` 170 | `inbox_event` 2,474 / 2,464 (newest 07:41:55 / 07:29:31); `sync_record` newest change 07:41:55 / 07:27:37; listener checkpoints committed 07:53–07:54 / 07:32–07:33 |
| `erp` | `customer` 1, `sales_order` 202 (newest 06:45:11), `order_line` 402, `reservation` 201, `erp_outbox` 716, `price` 3 | none |

- Everything written before the restore point is present.
- The only differences are the 10 inbox events and the record updates after 07:33:38: the last NT-04 resyncs, which drained at 07:38–07:41, and their echoes.
- On the restored database those resyncs are still waiting, so a hub switched to it would fetch them again.
- Its listener would resume from the 07:32–07:33 checkpoints and replay the events since, and inbox deduplication would absorb any it had already stored.

## Not covered

- **RB-12 steps 3–4 on AWS:** switching the hub to the restored database, the listener resuming from the restored checkpoint, and reconciliation on it. Locally, resubscribing from the checkpoint with redelivered events stored once is covered by FC-03 (TS-103) and FC-12 (TS-112).
- **The real RPO under write load:** the database was nearly idle between 07:33 and the request.
