# ADR-0024 · Console failure simulation: existing mechanisms only, a local-only lab tier, and labelled recorded proofs

| Field | Value |
|---|---|
| Status | Accepted for the local integration only · 17 Dec 2026 · AWS changes excluded |
| Date / stage | 17 Dec 2026 · console design baseline (CS0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | [C03 §5](../console/C03-CONSOLE-FUNCTIONAL-SPEC.md#5-failure-simulator-catalogue) · CFR-20–29 · CHG-08 · COQ-05 · [12 §3](../12-INTEGRATION-DESIGN.md#3-erp-integration-mock-erp-contract) · [17 §4](../17-TESTING-STRATEGY.md#4-failure-catalogue-and-proving-tests) |

## Context
The brief asks for buttons that break things (ERP down, 500/503, timeout, slow ERP, out of stock, duplicates, out-of-order events, lost response after commit, concurrent edits, silent drift, pause/resume, DLQ and replay) and for the console to show how SyncBridge responds, reusing the mechanisms built for testing. It also says that failures existing only in test fixtures need a small, isolated test-control interface or clearly labelled simulation, and that private ERP admin APIs stay behind a secure server-side interface.

The existing mechanisms include mock ERP fault rules, event redelivery, ERP admin edits, Hub recovery operations and org changes. Validate actual effects against C03, including redelivery with the same event ID.

## Problem
Which failures may the console trigger, through what, and how is anything else shown without misleading the viewer?

## Decision
1. **Live tier** uses existing mechanisms on isolated synthetic targets. Require CHG-04 targeted removal before rule control. ERPADM-03 global deletion is forbidden. Only one mutating run per dedicated environment. Verify owner, expiry, version and current values before cleanup.
2. **Lab tier** uses local Toxiproxy with independent teardown. Global effects without native expiry, including temporary pause and share experiments, also require this exclusive disposable environment. Refuse unsafe configurations. A permanent one-shot edit needs explicit review and verified recovery.
3. **Recorded tier:** failures that cannot be triggered safely or at all against a real org (hub crash mid-saga, Salesforce duplicate or out-of-order delivery, replay-ID expiry, org limit reached) are shown as recorded runs of their proving tests, on a separate screen, marked "Recorded · not live" with date and commit, and never on the live canvas or stream.
4. **No new failure mechanism in the hub.** No chaos endpoints, no runtime timing controls. Shorter retry delays and settle window for demos are start-up configuration (the demo timing preset), shown in the banner.
5. All ERP admin calls go through the BFF's allow-list; the browser never sees the ERP or its key.

## Alternatives considered
| Option | Why not chosen |
|---|---|
| Add chaos endpoints to the hub (kill a worker, cut a connection, change retry delays at run time) | Puts failure injection inside the production artefact; a run-time switch over delivery behaviour the design deliberately does not have |
| Animate failures from scripts without triggering them | Shows what should happen, not what does; a reviewer could not trust anything on screen |
| Docker socket in the console to kill or restart containers | Gives a web-facing process control of the host; unsafe even locally (COQ-05 option B) |
| Expose the ERP admin API to the browser behind a login | The brief requires it to stay server-side; arbitrary admin calls are not needed |

## Advantages
- Every live failure on screen is the real thing, handled by the real hub code.
- The production images gain no new failure switch; the lab exists only on a laptop.
- What cannot be shown live is still explained, honestly labelled.

## Disadvantages
- Some failures are only recorded, not live.
- Demos that wait on retries or the settle window need the timing preset, which differs from production values.

## Consequences
- Simulator catalogue C03 §5 is the list of allowed controls; adding one needs a catalogue row, an allow-list entry and a CTS-024 case.
- Toxiproxy in local Compose (CHG-08); recorded proofs bundled in the image (CT-4.7).

## Risks
| Risk | Mitigation |
|---|---|
| Abandoned or unknown effect | Keep original native expiry or independent teardown. On restart assume no ownership. Block further changes pending review. |
| Lab enabled on AWS | Start-up check and test (CTS-033) |
| A recorded proof mistaken for live | Separate route, banner, never on the live stream (CTS-023) |

## Technical justification
The value of the console is that a viewer can trust what it shows. Using only mechanisms that already exist, keeping the dangerous ones on the laptop, and labelling recordings keeps that trust and keeps the hub's production surface unchanged.
