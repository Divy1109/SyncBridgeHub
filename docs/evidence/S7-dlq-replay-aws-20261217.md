# Evidence · Dead-lettered ERP command replayed on AWS · 17 Dec 2026

**Scope:** UC-11 (FR-23, FR-36, FR-37) on the demo stack (`9579874`) and the Developer Edition org. Account `001…85llQAA` is linked to ERP customer C-000045. Synthetic data; record IDs shortened.

**Demo-only setting.** The normal command back-off (30 s, 2 min, 10 min, then 30 min) needs about 3 h 15 min to reach SQS `maxReceiveCount` 10. For this demo only:
- I put the String parameter `/syncbridge/demo/syncbridge/erp/commands/retry-delays` = `5s,5s,5s,5s`, then restarted the hub container.
- Afterwards I deleted the parameter and restarted the hub again, so the defaults apply.

Nothing else changed.

## Steps and timeline (UTC)

| Time | Who / system | What | Result |
|---|---|---|---|
| 04:49:09 | Operator (script, ERPADM-01) | Fault rule: `PUT /erp/v1/customers/*/shipping-address` → `HTTP_500`, probability 1, expires in 1 h | 201 |
| 04:49:39 | Salesforce | Account `ShippingStreet` → "21 Demo Replay Street" (anonymous Apex) | Committed |
| about 04:49:40 to 04:50:31 | Hub → ERP | 10 deliveries, 5 s apart, each with 3 in-call attempts; every attempt failed `ERP_5XX` | RETRYABLE |
| 04:50:31.940 | Hub | ERP circuit breaker OPEN (API-01) | |
| 04:50:38.083 | Hub (DLQ ingestor) | `UpsertCustomerAddress` dead-lettered: QUE-02, receive count 11, last failure `ERP_5XX` | DLQ message NEW; API-01 `dlq.open` 1 |
| about 04:54 | Operator (script, ERPADM-03) | All fault rules removed | 204 |
| about 04:54 | Operator (console, DLQ tab) | Replay with a reason (API-17) | DLQ message REPLAYED, version 2 |
| 04:54:43.182 | Hub | UpsertCustomerAddress → `syncbridge-erp-commands.fifo` | PUBLISHED |
| 04:54:43.360 | ERP | `ADDRESS_CHANGED` C-000045, version 7, "21 Demo Replay Street, Pune, MH 411019, IN" | RECEIVED |
| 04:54:43.447 | Hub | Same value as last seen on the ERP | ECHO |

## Results

- **Failure path:** after 10 failed deliveries, SQS moved the command to the DLQ. The hub recorded it within 7 s, with its type, group (`customer:001…85llQAA`) and last failure code.
- **Breaker:** the ERP circuit breaker opened after the failures. After the replay, API-01 no longer reported it.
- **Replay:**
  - The command reached the ERP 0.18 s after it was re-published.
  - It kept its original command ID (`01a28255-a4c7-…`, created at the 04:49:39 edit).
  - The customer moved from version 6 to 7 with one event, and its echo was suppressed.
- **Afterwards:**
  - API-01 showed `dlq.open` 0 and every backlog at 0.
  - The hub was UP with default delays, and no `retry-delays` parameter remains.
  - ALR-01 (`dlq-open`) went to ALARM at 04:52:57 and back to OK at 05:00:57. After that, no alarm was in ALARM.
- **Not covered:**
  - The `REPLAYED_STALE` alternative, where the record has moved on before the replay.
  - The admin Discard action.
  - `REPLAYED_STALE` is covered locally by TS-129 (`DlqReplayIT`); Discard was not tried on AWS.
