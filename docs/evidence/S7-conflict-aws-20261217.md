# Evidence · Concurrent address edits on AWS: conflict opened and resolved · 17 Dec 2026

**Scope:** UC-09 (FR-12 AC1, FR-13) on the demo stack and the Developer Edition org. Account `001…85llQAA` is linked to ERP customer C-000045. Synthetic data; record and user IDs shortened.

**How the edits were made.** A script run by the operator timed both edits to the same second:
- The ERP edit was an ERPADM-05 `PATCH /erp/admin/customers/C-000045` on the host. The API key was read there from SSM and never printed.
- The Salesforce edit was an `update` of `ShippingStreet` from anonymous Apex, run as the operator's user.

## Run 1 (`9579874`): the edit was lost (FC-50)

| Time | System | What |
|---|---|---|
| 05:05:14.000 | Salesforce | the operator's edit "30 Sales Office Road" committed (CDC commit timestamp) |
| 05:05:14.215 | ERP | Edit "31 Warehouse Gate Road" |
| 05:05:15.280 | Hub → Salesforce | ERP edit applied ("only ERP changed"), written to Salesforce; write success confirmed the Salesforce side and moved the base |
| 05:05:16.509 | Hub | the operator's change event processed as "only SALESFORCE changed since the base"; "30 …" sent to the ERP (version 9) |
| after | Hub | Echo of the hub's write processed as a revert; "31 …" sent to the ERP again (version 10) |

- **Outcome:** both sides ended on "31 Warehouse Gate Road". The ERP briefly held "30 …", the operator's edit was lost, and no conflict opened.
- **Cause:** Salesforce writes are not conditional, so the hub's write replaced the operator's earlier-committed edit. The hub confirmed its write before the operator's change event arrived, so it compared that event with the new base.
- **Fix:** FC-50, in 0.8.26 (`5cff330`), deployed with the rollout of run 49985362356 (success, smoke checks passed).

## Run 2 (`5cff330`): the conflict opened and was resolved

At 05:45 a first attempt got through only its Salesforce half:
- Every SSM command from the operator's CLI login came back `AccessDenied` on the host, because the login session was older than 12 hours.
- The Salesforce edit, "32 Sales Office Road", synced to the ERP as an ordinary edit, and its ERP echo was suppressed.
- The operator ran `aws login` and the script again.

| Time | System | What | Result |
|---|---|---|---|
| 05:50:29.011 | ERP (script) | Edit "35 Warehouse Gate Road", version 12 | 200 |
| 05:50:29.136 | Hub | ERP event: "only ERP changed since the base" | APPLIED |
| about 05:50:29.8 | Salesforce (script) | the operator's edit "34 Sales Office Road" committed (time read just after the `update`) | |
| 05:50:30.144 | Hub → Salesforce | Write of "35 …" accepted (write 20) | SUCCEEDED |
| 05:50:30.405 | Hub | the operator's change event: "overwritten by the hub's write to SALESFORCE at 05:50:30.152; changes 40 ms apart, within the 2000 ms tolerance" | CONFLICT; case opened (`LAST_WRITER_WINS`, skew 40 ms) |
| 05:50:30.686 | Hub | Echo of the hub's write: "the hub's own write to SALESFORCE" | NO_CHANGE; case stays open |
| 05:52:14.903 | Operator (console, Conflicts tab) | Take Salesforce, reason "Sales confirmed the office address" (API-23) | Case RESOLVED, version 1 |
| 05:52:15.720 | Hub → ERP | `UpsertCustomerAddress` "34 …" | PUBLISHED; ERP version 13, echo suppressed |
| 05:52:15.805 | Hub → Salesforce | Account write "34 …" (write 21) | SUCCEEDED; CDC echo suppressed |

## Results

- **Concurrent edits reached an operator:**
  - The case held both values: Salesforce "34 Sales Office Road" and ERP "35 Warehouse Gate Road", with base "35 …".
  - Nothing was written to either side between the conflict and the decision. The ERP saw no command, and the echo changed nothing.
- **Resolution wrote both sides:**
  - Salesforce held the hub's "35 …", not the operator's value, so the resolution wrote "34 …" to Salesforce as well as to the ERP.
  - Both systems end on "34 Sales Office Road, Pune, MH 411019, IN". The Account shows `SB_Sync_Status__c` SYNCED, and no case is open.
- **Observation (not changed):**
  - In both runs the Salesforce CDC commit timestamp was a whole second: 05:05:14.000, and 05:50:29Z against about 05:50:29.8 read in Apex.
  - So a skew measured against Salesforce can be off by up to 1 s. The 2 s tolerance is wider, so a pair it calls clearly apart is at least 1 s apart.
- **Not covered on AWS:**
  - Take ERP and Custom resolutions.
  - The clearly-later and clearly-earlier overwritten-edit outcomes.
  - All are covered locally (`AddressConflictIT`, `ConflictResolverTest`).
