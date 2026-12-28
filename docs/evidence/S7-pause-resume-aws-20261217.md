# Evidence · Pausing and resuming ERP dispatch on AWS · 17 Dec 2026

**Scope:** UC-12 (FR-33, FR-34) on the demo stack (`9579874`) and the Developer Edition org. The operator paused and resumed the flow from the Sync Monitor console (API-20, `PUT /flows/{flowId}/state`). The Salesforce change was made with Apex. Account `001…85llQAA`, linked to ERP customer C-000045. Synthetic data; record IDs shortened.

## Steps and timeline (UTC)

| Time | Who / system | What | Result |
|---|---|---|---|
| 04:38:22.895 | Operator (console) | Pause `erp-dispatch`, reason "Demo: ERP maintenance window" | Flow PAUSED, version 1 |
| 04:39:06 | Salesforce | Account `ShippingStreet` → "15 Demo Service Road" (anonymous Apex) | Committed |
| 04:39:06.859 | Hub | Account CDC `UPDATE` received | RECEIVED |
| 04:39:06.957 | Hub | `shipping_address` APPLIED: only SALESFORCE changed since the base | PROCESSED |
| 04:39:07.805 | Hub | UpsertCustomerAddress → `syncbridge-erp-commands.fifo` | PUBLISHED |
| about 04:39:30 | Hub status (API-01) | `erpCommandsVisible` 1; every other backlog 0; no ERP event | Waiting |
| 04:40:36.856 | Operator (console) | Resume `erp-dispatch` | Flow RUNNING, version 2 |
| 04:40:37.134 | ERP | `ADDRESS_CHANGED` C-000045, version 6, "15 Demo Service Road, Pune, MH 411019, IN" | RECEIVED |
| 04:40:37.296 | Hub | Same value as last seen on the ERP | ECHO |

After the resume, API-01 showed every backlog at 0, including `erpCommandsVisible`.

## Results

- **While paused:** the hub still received and applied the Salesforce change and published the command. The command waited in SQS for 89 s and the ERP received nothing.
- **On resume:** the waiting command reached the ERP 0.28 s after the resume (04:40:36.856 → 04:40:37.134).
- **Delivered once:** the customer moved from version 5 to 6 with a single address event, and the hub recognised that event as the echo of its own command.
- **Console attribution:** the flow row records who changed it, when, and the reason; the version goes up on each change.
- **Not covered:** a pause long enough to approach SQS retention (14 days), and pausing the other six flows. Pausing `sf-write` is covered locally by TS-013 (`OpsFlowPauseIT`); the other flows and long pauses were not tested on AWS.
