# C08 · Console Testing

**Status:** Proposed · v0.1.2 · 17 Dec 2026
**Owner role:** QA architect · **Source of truth for:** console test levels, tools, the console test catalogue (CTS), gates and evidence
**Related:** [C02 requirements](C02-CONSOLE-REQUIREMENTS.md) · [C10 roadmap](C10-CONSOLE-ROADMAP.md) · [17 hub testing](../17-TESTING-STRATEGY.md)

**Fixture coverage.** [Vitest](../../console/fixtures/store.test.ts) checks state transitions, recovery guards and isolated checkpoint outcomes. [Playwright](../../console/e2e/console.spec.ts) checks both direct entries, axe on the home screens, record actions and cross-tab updates in Chromium. These are partial CTS exercises. Real authentication, live adapters, other browsers and release gates remain pending.

**Live checks.** Run `npm test` in console for the signed OIDC and fixture tests. The [loopback smoke](../../console/LIVE.md) validates local projections and five isolated product fault responses. The fixture browser suite cannot prove an org sign-in.

## 1. Principles

The hub's rules apply unchanged: each test is named for the failure it proves and carries its CTS ID in a one-line comment; no real sleeps (fake timers in Vitest, Playwright's auto-waiting with explicit timeouts, never `waitForTimeout`); seeded randomness; no test is skipped, weakened or deleted to get a green build; reported results are only commands actually run.

Two console-specific rules:

1. **Honesty is tested.** The data bindings of [C04 §7](C04-CONSOLE-ARCHITECTURE.md#7-data-bindings-what-each-visual-is-drawn-from) have tests that feed recorded upstream responses and assert the exact visual state, including "unknown" for missing data.
2. **Upstream contracts are tested against the real thing.** The BFF's zod schemas are checked against the real hub and mock ERP running in Compose, not only against hand-written mocks.

## 2. Test levels

| Level | Scope | Tools | Runs | Needs |
|---|---|---|---|---|
| Unit (web) | Components, view-model mappers, formatting, motion queue | Vitest, Testing Library, axe-core | Every push | Nothing |
| Unit (BFF) | Allow-lists, validation, token minting, observer scheduling, simulator engine, scenario engine with a fake clock | Vitest, undici MockAgent | Every push | Nothing |
| Module rules | §4.1 of C04 | dependency-cruiser | Every push | Nothing |
| Contract | BFF schemas vs real hub and ERP responses; hub accepts console tokens | Vitest against Compose | Every push (CI job `console`) | Docker |
| End to end (CI) | Browser → BFF → hub + mock ERP + WireMock org stubs | Playwright (Chromium, Firefox, WebKit) | Every push | Docker |
| End to end (org) | Salesforce-started scenarios against the Developer Edition org | Playwright scripts run by hand, results recorded | Per milestone | The org, local or AWS |
| Non-functional | Budget soak, memory, page performance, accessibility, ZAP | Playwright + custom soak, Lighthouse CI, ZAP baseline | Per milestone | Docker / AWS |
| Hub-side | Tests for CHG-01, CHG-02 in the hub; CHG-03, CHG-04 in the mock ERP | JUnit, Testcontainers (existing harness) | `./mvnw verify` | Docker |

### 2.1 What CI can and cannot cover

CI has no org (CNFR-14). Without Pub/Sub, a Salesforce change cannot reach the hub in CI. So:

- **Covered in CI:** sign-in with a fake OAuth provider (BFF test double, never in production builds), every ERP-started flow (fulfilment, ERP address changes → hub → WireMock org writes), hub-to-ERP commands started by an API-07 resync against the WireMock org stubs, recovery actions, simulator arm/disarm round trips against the real mock ERP, all bindings and budgets.
- **Org-only, recorded:** SCN-01, 03, 04 (Salesforce half), 05, 06, 07, 08, 09, 10, 12. Each org run is a Playwright script with checkpoints; its output goes into an evidence file.

## 3. Environments and data

| Environment | Stack | Org | Data |
|---|---|---|---|
| Vitest | none | none | Recorded upstream responses in `console/*/test/fixtures/`, scrubbed and synthetic |
| CI Compose | hub (`local,local-auth,all`), mock ERP, PostgreSQL, ElasticMQ, WireMock org stubs, console (`local`), Toxiproxy (`lab`) | WireMock | Hub and ERP seeds; console tests create their own records with unique names |
| Local with org | as above with the developer's `.env` | Developer Edition | Worked-example data |
| AWS demo | Topology A + console | Developer Edition | Worked-example data |

## 4. Test catalogue

| ID | Proves (named for the failure it prevents) | Level | Requirement |
|---|---|---|---|
| CTS-001 | A user is signed in only after a valid PKCE exchange, `state` and `nonce` | Unit (BFF) | CFR-01 |
| CTS-002 | A user without a SyncBridge custom permission gets no session | Unit (BFF) + e2e | CFR-01 |
| CTS-003 | A signed-out or expired session cannot call the API or keep its stream | Unit + e2e | CFR-03 |
| CTS-004 | The BFF refuses to start with invalid configuration, or with lab on in demo mode | Unit (BFF) | CNFR-06, CFR-28 |
| CTS-005 | A non-GET request without the CSRF token or with a foreign Origin is refused | Unit (BFF) | CNFR-06 |
| CTS-006 | Session rate limits answer 429 with `Retry-After` | Unit (BFF) | C05 §1 |
| CTS-007 | Duplicate Hub intents share a key, changed bodies fail and the receiver applies the effect once | Contract | C05 §1 |
| CTS-008 | Errors retain safe codes without leaking upstream payloads | Unit | C04 §10 |
| CTS-009 | An ID or parameter outside its pattern or bound never reaches an upstream URL or body | Unit (BFF), property-based (fast-check) | C06 §6 |
| CTS-010 | The Salesforce panel's sync status equals the org field it read | Unit (web) | CFR-07 |
| CTS-011 | The ERP panel shows stock, orders and reservations as the ERP returned them | Unit (web) + contract | CFR-11 |
| CTS-012 | Banner updates within 5 s of receipt, retaining real source age | e2e | CFR-04 |
| CTS-013 | A panel whose source stopped answering says "stale" with the reason within 15 s | e2e (stop the hub container) | CFR-19 |
| CTS-014 | Focusing a record in any panel resolves the same sync record and correlation in all three | Unit (BFF) + e2e | CFR-06 |
| CTS-015 | Presentation mode shortcuts work and can be turned off; focus is never moved by live data | e2e | CFR-35, C07 §6 |
| CTS-016 | The observer never exceeds 55 ops-api reads a minute with 1, 5 or 20 browsers | Unit (fake clock) + soak | CNFR-04 |
| CTS-017 | Unchanged data yields only freshness heartbeats | Unit | C04 §5 |
| CTS-018 | A reconnecting browser receives missed events, or a snapshot when the buffer has moved on | Unit + e2e | C04 §5 |
| CTS-019 | No hidden ERP polling or Hub detail requests when unused, idle status at most every 30 s | Unit | C04 §5 |
| CTS-020 | Every flow-canvas state comes from its bound field; a missing field draws "unknown", never a guess | Unit (web) with recorded API-33/API-12 bodies | CNFR-01, CFR-13 |
| CTS-021 | Queue and backlog counters equal API-01 at the same tick | Unit (web) | CFR-15 |
| CTS-022 | Permitted evidence matches source fields, no viewer bypass in JSON, errors, exports, SSE or cached details | Contract + unit | CFR-17 |
| CTS-023 | Recorded proofs never appear on the live stream or canvas | Unit (BFF) + e2e | CFR-29, CNFR-01 |
| CTS-024 | Arming each Live control creates exactly its documented mechanism and nothing else (one case per SIM) | Contract (real mock ERP and hub) | CFR-21 |
| CTS-025 | Native expiry and independent lab teardown survive lost browser and BFF. No fake countdown for permanent edits. | Clock + integration | CFR-21 |
| CTS-026 | Restart neither adopts an unknown rule nor extends expiry. No global deletion or recreation. | Contract | CFR-23, CNFR-10 |
| CTS-027 | A scenario checkpoint never passes on time alone; a timeout shows the last observed state | Unit (BFF) | CFR-31 |
| CTS-028 | Every scenario step has "what happens", "why it works" and at least one resolving link | Content lint on `scenarios/*.yaml` | CFR-32 |
| CTS-029 | Reset preserves existing pause, unrelated rule, changed price, share and held stock, and reports partial effects | Contract | CFR-34 |
| CTS-030 | No Salesforce token, hub token or key is ever in browser storage, cookies (other than the session) or responses | e2e (storage and network capture) | CNFR-06 |
| CTS-031 | A viewer's forged action is refused by the BFF before any upstream call | Unit (BFF) | CFR-02 |
| CTS-032 | The built web bundle contains no secret and the browser never calls the hub, ERP or Toxiproxy directly | Build scan + e2e network capture | CNFR-06 |
| CTS-033 | Lab routes and the lab adapter do not exist in demo mode | Unit (BFF) + e2e (demo config) | CFR-28 |
| CTS-034 | A recovery action is audited by the hub with the signed-in user as actor and the console issuer | Contract | CFR-24 |
| CTS-035 | The BFF's ops-api schemas parse the real hub's responses for every read it uses | Contract | C05 §5 |
| CTS-036 | The BFF's ERP schemas parse the real mock ERP's responses, CHG-03 and CHG-04 included | Contract | C05 §5 |
| CTS-037 | The hub accepts a console token per role and rejects wrong key, audience, expiry and a disabled issuer | Contract (hub side has its own JUnit tests) | CHG-01 |
| CTS-038 | The timing banner shows the values API-01's settings block reports | Contract | CHG-02, CFR-04 |
| CTS-039 | Rolling charges include checks, pagination and retries and survive restarts | Contract | CNFR-05 |
| CTS-040 | SCN-01 against the org: Closed Won from the console reaches COMPLETED and SYNCED | e2e (org, recorded) | CFR-08, 09 |
| CTS-041 | SCN-03, 04, 05 and 07 against the org reach their checkpoints | e2e (org, recorded) | CFR-10, 25 |
| CTS-042 | SCN-06, 08, 09, 10 and 12 against the org reach their checkpoints | e2e (org, recorded) | CFR-26, 27 |
| CTS-043 | ERP-started flows (ship, deliver, ERP address change, duplicates, late events) end in the expected hub and org-stub state | e2e (CI) | CFR-12, SCN-02, SCN-11 |
| CTS-044 | C05 §4.4 matrix for every route. Cancel causes zero mutations. Unsupported preview flags are refused. Only supported actions show Hub effects. | e2e + contract | CFR-24, 27 |
| CTS-045 | Each Lab control cuts and restores its link, and the hub recovers with nothing lost | e2e (CI, `lab` profile) | CFR-28 |
| CTS-046 | Accessibility: axe finds no serious or critical issue on SCR-01–09; keyboard path through SCN-01 | e2e (3 browsers) | CNFR-08, 09 |
| CTS-047 | Open bookmarked ERP order signed out. Return to it, reload, pick, ship, verify consumed hold, return to filtered list without Playground. Verify address, product, price and stock edits against the source. | e2e | CFR-36 |
| CTS-048 | Open Hub independently, locate by record, inspect timeline and submit eligible resync, resolve a conflict, inspect a diff and replay a valid command with audit and outcome verification | e2e | CFR-36 |
| CTS-049 | No sibling bundles, subscriptions or state required. Unavailable ERP leaves Hub readable and vice versa until shared session checks expire. Verify keyboard and Back. | e2e | CFR-36 |
| CTS-050 | Reject wrong org, signature, issuer, audience, nonce, expiry, unsafe return and replay. Revocation or role loss ends API and all streams within C06 bounds. | Contract + real callback | CFR-01–03 |
| CTS-051 | Denied or lost permit, exhausted cap or missing feedback never causes bypass. Check issuer separation, duplicate reports, tag and allowance after restart. | Hub IT + BFF | CNFR-05, CHG-10 |
| CTS-052 | Tagged user edit reaches ERP and win starts one saga. Genuine integration echoes stop. Exercise EchoPolicy and OpportunityChangeHandler as a real non-integration user. | Org evidence | CFR-08–10 |
| CTS-053 | Drop replies to draft, address and fault creation. Double-click, refresh and restart never trigger a blind resend. Ambiguity blocks progression. | Contract + e2e | C05 §1 |
| CTS-054 | Stale version requires review on API-13/14/20/23/35. Only eligible ERP command replays with original ID. Reject malformed and event bodies. | Contract | CFR-24, 27 |
| CTS-055 | Second actor cannot take over or reset a run. Failed cleanup, lab guard loss and restart block conflicting mutations. | Contract | CFR-21, 34 |
| CTS-056 | Draft CDC can be SKIPPED with zero saga. Verify HELD at confirmation, CONSUMED at shipping and separate business and integration outcomes on shortage. | Org + Compose | SCN-01–03 |
| CTS-057 | Real API-08/12/33/36 fixtures, pending publication, no inferred source, truncated history, tie times and missing circuit yield truthful visuals | Contract + web | CFR-06, 13–19 |
| CTS-058 | Two tabs change focus, reconnect across eviction and receive only their own generation. Detail age and paced lag stay separate. | e2e + fake clock | CNFR-02, 04 |
| CTS-059 | A missed HALF_OPEN, same-attempt retry, late duplicate, no conflict, healthy lanes and a claimed fetch cannot pass a stronger checkpoint | Scenario fixtures + isolated runs | SCN-06–12, FC-09, FC-33, FC-50, FC-53 |
| CTS-060 | Both app links reload through Caddy. Authenticated SSE survives multiple heartbeat intervals and reconnects. Public ERP, permit, host app and lab ports remain inaccessible. | Deployment smoke | CNFR-06 |

Pair console assertions with the Hub proofs in [17](../17-TESTING-STRATEGY.md). Use TS-101 and TS-111 for recorded crash and replay-gap evidence, TS-109 for FC-09, TS-113/114 for isolated network faults and TS-115–117 for governor behaviour. Keep console evidence separate from those backend results.

**Implemented so far (17 Dec 2026).** CTS-016 to 019 as fake-clock unit tests in [`observer.test.ts`](../../console/bff/src/observer.test.ts); the soak half of CTS-016 is the 40-second read-only run of [`bff/observe.ts`](../../console/bff/observe.ts) against the local stack. Stream ownership for CAPI-05/06 in [`server.test.ts`](../../console/bff/src/server.test.ts). The e2e half of CTS-018 is not written.

## 5. Non-functional tests

| Test | Target | Where |
|---|---|---|
| Observer budget soak: 60 min, 20 tabs, a scenario every 5 min | ≤ 55 reads/min every minute (hub's own counter) | CI nightly, local |
| BFF memory soak: same load | RSS ≤ 160 MB, limit 192 MB *(proposed)* | Local, then AWS |
| Single focus at full cadence, API-33 queryable fact → store | p95 ≤ 3 s, report render lag, rotation and multi-focus separately | 50 timestamped samples *(proposed)*, mark unmeasurable when origin time unavailable |
| Page performance on SCR-02, 06 and 07 direct entries | LCP ≤2.5 s, initial JS ≤350 KB gzip each | CI |
| ZAP baseline against `/console/` | 0 FAIL | AWS (CT-6.5) |
| Trivy image scan | 0 HIGH/CRITICAL | CI |

## 6. Gates

| Gate | Condition |
|---|---|
| Every push | Lint, typecheck, module rules, unit, contract, CI e2e green; hub `./mvnw verify` green if hub code changed; `python3 scripts/docs_check.py` 0 problems |
| Slice done (CM1–CM6) | The slice's CTS rows green 3 runs in a row; org runs for the slice recorded |
| Console release | All applicable CTS green, local isolated proof for restricted paths and approved AWS subset only. Record disabled scope and unresolved gaps. Inconclusive is never a pass. NFR table measured, ZAP 0 FAIL. |

## 7. Evidence

Measured results go to `docs/evidence/console-<topic>-<date>.md` in the format of [17 §9](../17-TESTING-STRATEGY.md#9-evidence-reports): soak, latency, Lighthouse, ZAP, org scenario runs (CFR-37 exports), each with commit and environment. Evidence files are never edited afterwards.
