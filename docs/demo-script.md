# SyncBridge demo script

**Status:** v1.0.0 · 17 Dec 2026
**Owner role:** Staff engineer presenting the demo · **Source of truth for:** the order and content of the live demo on AWS and the Developer Edition org
**Related:** [06 §4 journeys](06-FUNCTIONAL-SPECIFICATION.md#4-end-to-end-user-journeys) · [17 §2 test levels](17-TESTING-STRATEGY.md) · [16 §7 runbooks](16-OBSERVABILITY-AND-OPERATIONS.md#7-runbooks) · [last recorded run](evidence/demo-2026-12-17.md)

Eight scenarios, about 40 minutes with the waits. Each step says who does it, what the audience should see, and how long it took on the recorded run. All data is synthetic ("Northwind Traders" demo set); show no org URL, org ID or username on screen.

## 0. Before the demo

| Check | How | Expected |
|---|---|---|
| Stack deployed | `deploy.yml` with `rollout=true` and the full commit hash | Smoke checks pass: readiness `UP` through TLS, no alarm in ALARM |
| Org connected | Sync Monitor app → Overview | Listener ACTIVE on the three channels; every backlog 0 |
| Catalogue in Salesforce | Products tab | The ERP's products with standard price book entries (created by reconciliation, FR-28) |
| Demo Account | An Account with a Pune shipping address, linked to an ERP customer | Record page SyncBridge panel: SYNCED |
| AWS CLI login | `aws login` (profile for the demo account) | Under 12 hours old: the ERP admin calls go through SSM and fail with AccessDenied on an older login |

ERP admin calls (ERPADM-xx) run on the Compose host through SSM Run Command. The script reads the ERP API key there from Parameter Store and never prints it.

## 1. A won deal becomes an ERP order (UC-02, J1)

1. **Presenter:** create an Opportunity on the demo Account, standard price book, 2 × SKU-PUMP-100.
2. **Sales user:** set the stage to Closed Won.
3. **Show:** the record page panel goes PENDING, then SYNCED with the ERP order number; Sync Monitor → Sagas shows five steps SUCCEEDED, attempt 1 each.

*Recorded:* Closed Won → saga COMPLETED in 3.3 s.

## 2. The ERP ships the order (UC-04)

1. **ERP:** ERPADM-04 `POST /erp/admin/orders/{id}/fulfilment {"status":"SHIPPED"}`, then DELIVERED.
2. **Show:** the Opportunity's ERP status moves forward; the record timeline shows the hub's own CDC echo recognised and not sent back.

*Recorded:* ERP event → Salesforce field in 0.9 s.

## 3. Out of stock: the saga compensates (UC-02 alternative)

1. **Presenter:** an Opportunity for 10 × SKU-SEAL-005 (the ERP holds 6); **sales user** sets Closed Won.
2. **Show:** saga COMPENSATED before the pivot; the Opportunity says FAILED with "Insufficient stock … ERP order … cancelled".

*Recorded:* event → compensation done in 3.7 s.

## 4. The address both ways (UC-07, UC-08)

1. **Sales user:** change the Account's shipping street. **Show:** the ERP customer has the new address; the ERP's echo is not written back.
2. **ERP:** ERPADM-05 `PATCH /erp/admin/customers/{id}` with another street. **Show:** the Account has it; the CDC echo is not sent back.

*Recorded:* Salesforce → ERP 1.7 s from CDC receipt; ERP → Salesforce 1.1 s.

## 5. Pause and resume ERP dispatch (UC-12)

1. **Operator:** Sync Monitor → Flows → pause `erp-dispatch` with a reason.
2. **Sales user:** change the address again. **Show:** the hub applies it and publishes the command; the ERP receives nothing.
3. **Operator:** resume. **Show:** the command arrives once; the flow row records who, when and why.

*Recorded:* the command reached the ERP 0.28 s after resume.

## 6. A poisoned command, dead-lettered and replayed (UC-11)

1. **ERP:** ERPADM-01 fault rule, `PUT /erp/v1/customers/*/shipping-address` → HTTP 500, probability 1.
2. **Sales user:** change the address. **Show:** retries, the circuit breaker opening, then the command in Sync Monitor → DLQ, and ALR-01 firing.
3. **ERP:** ERPADM-03 remove the fault rules. **Operator:** replay with a reason.
4. **Show:** the command reaches the ERP with its original command ID; the DLQ is empty and ALR-01 clears.

*Recorded:* 10 deliveries took about a minute only because the retry delays were shortened to 5 s for the demo (a String parameter `…/erp/commands/retry-delays`, deleted afterwards). With the default delays reaching the DLQ takes about 3 h 15 min. Replay → ERP 0.18 s.

## 7. Both sides edit at once: a conflict case (UC-09)

1. **Presenter:** one script makes the ERP edit (ERPADM-05) and the Salesforce edit within the same second.
2. **Show:** Sync Monitor → Conflicts has a case with both values and the base; nothing was written to either side meanwhile.
3. **Operator:** Take Salesforce (or Take ERP) with a reason. **Show:** both systems hold the chosen value; the Account is SYNCED.

*Recorded:* the two edits were 40 ms apart, inside the 2 s tolerance; the decision was written to both sides within 1 s.

## 8. Silent drift found and repaired (UC-13, J3)

1. **ERP:** two ERPADM-08 silent edits (no event): a price, and the demo customer's street.
2. **Operator:** Reconciliation → run now. **Show:** both records skipped as in flight (FR-29, 15-minute settle window).
3. **After 15 minutes, run again. Show:** two `FIELD_MISMATCH` diffs. The ERP-owned price is repaired automatically and verified. The two-way address diff waits.
4. **Operator:** Repair the address diff → a conflict case → Take ERP. **Show:** the diff REPAIRED after verification.

*Recorded:* run 2 took 1.4 s; the price was verified 9 s after its repair, the address 5 s after the decision.

## After the demo

- Delete test Opportunities, which go to the Recycle Bin. Reconciliation leaves Opportunities deleted in Salesforce alone (FC-52).
- Remove fault rules and any demo-only parameters, then restart the hub.
- Run `destroy.yml` when the demo stack is no longer needed (about US$1.25 a day).
