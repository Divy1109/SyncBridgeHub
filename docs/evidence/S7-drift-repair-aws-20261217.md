# Evidence · Drift found and repaired by reconciliation on AWS · 17 Dec 2026

**Scope:** UC-13 (FR-28, FR-29, FR-30, FR-45), TS-012 and FC-35 on the demo stack and the Developer Edition org:
- The price of `SKU-VALVE-020` (ERP `P-000102:INR`), which the ERP owns.
- The shipping address of Account `001…85llQAA` / ERP customer C-000045, which both systems can edit.

Synthetic data; record IDs shortened. The hub ran `039e72c` up to the second run and `dcac5a1` (FC-51 fix, deploy run 49991704616, smoke checks passed) for the repair.

**How the drift was made.** A script run by the operator made two ERPADM-08 silent edits on the host. The ERP API key was read there from SSM and never printed. Each edit changed the ERP row and its version and emitted no event, as an edit made outside the integration would.

## Timeline (UTC)

| Time | Who / system | What | Result |
|---|---|---|---|
| 05:56:34 | Operator (script, ERPADM-08) | Price `P-000102:INR` 180000 → 195000 minor units (₹1,800 → ₹1,950) | 200; no event |
| 05:56:34 | Operator (script, ERPADM-08) | Customer C-000045 street "34 Sales Office Road" → "36 Quiet Lane" | 200; version 14; no event |
| 05:56:49 | Hub (API-26, scope account and price) | Run 1 | COMPLETED: 2 compared, 0 diffs, **2 skipped in flight** |
| 06:12:03 | Hub (API-26, same scope) | Run 2, after the 15 min settle window | COMPLETED in 1.4 s: 2 compared, 2 `FIELD_MISMATCH`, 1 auto-repaired, 4 API calls |
| 06:12:04 | Hub | Address diff: both values recorded, `repairAction` NONE, not auto-repairable | OPEN |
| 06:12:05 | Hub → Salesforce | Price diff: `WRITE_TO_SALESFORCE` (write 22); standard price book entry → 1950 | REPAIR_APPLIED |
| 06:12:14 | Hub (FR-45) | Price re-read on both sides; hashes equal | **REPAIRED** |
| after 06:12 | Follow-up | FC-51 found in the address diff (see Results), fixed in `dcac5a1` and deployed | |
| 06:31:15 | Operator (console, Reconciliation tab, API-30) | Repair the address diff | Case opened (Salesforce "34 …", ERP "36 …"); diff REPAIR_QUEUED |
| 06:31:45 | Operator (console, Conflicts tab, API-23) | Take ERP | Case RESOLVED |
| 06:31:46 | Hub → Salesforce | Account write "36 Quiet Lane" (write 23); CDC echo suppressed | SUCCEEDED |
| 06:31:50 | Hub (FR-45) | Address re-read on both sides; hashes equal | **REPAIRED** |

## Results

- **In-flight rule:** run 1 checked nothing that had changed in the previous 15 minutes (FR-29), so the silent edits did not count yet. Run 2, after the window, found both.
- **ERP-owned drift (TS-012):** the price was repaired without an operator and verified 9 s later. Salesforce shows 1950.
- **Two-way drift (FC-35):**
  - The address diff showed both values and wrote nothing. The operator's repair went through a conflict case.
  - Take ERP wrote "36 Quiet Lane, Pune, MH 411019, IN" to Salesforce. Verification passed; the Account shows `SB_Sync_Status__c` SYNCED, and no case is open.
- **Found and fixed, FC-51:**
  - Run 2's address diff showed Salesforce "Maharashtra", "INDIA". The org has state and country picklists, and reconciliation read the name fields.
  - Before the fix, the repair's verification would have failed, and every Account with an address would have been reported again on every run.
  - After the fix, verification compared the codes and passed.
- **Not covered on AWS:**
  - A clean follow-up run showing no Account reported. The Account settles only at 06:46; `ReconciliationDriftIT` covers it locally.
  - `order.status` silent edits.
  - The 21:00 UTC scheduled run.
