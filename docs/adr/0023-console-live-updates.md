# ADR-0023 · Console live updates: one server-side observer polls the ops-api within a fixed budget and pushes changes over Server-Sent Events

| Field | Value |
|---|---|
| Status | Accepted for the local integration only · 17 Dec 2026 · AWS changes excluded |
| Date / stage | 17 Dec 2026 · console design baseline (CS0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | [C04 §5](../console/C04-CONSOLE-ARCHITECTURE.md#5-the-live-model) · CFR-13–19 · CNFR-02, CNFR-04 · CRSK-11 · [11 §2.7](../11-API-SPECIFICATION.md#27-rate-limits) · [ADR-0019](0019-caching-caffeine.md) |

## Context
The console must show a transaction moving through the hub as it happens. The hub has no push channel: no Server-Sent Events, WebSocket or notification endpoint. Its ops-api allows 60 reads a minute per principal (`sub` + actor) and caches SQS depths for 30 s. A complete saga can take about 3 seconds. Several browser tabs may be open at once. The brief forbids new messaging systems.

## Problem
How do browsers get timely updates without changing the hub into a streaming server and without multiplying load on the ops-api?

## Decision
1. **One observer in the BFF** polls the ops-api for all browsers together, as `sb-viewer`/`console-observer`, on a fixed schedule worth at most 55 reads a minute: API-01 every 5 s; the focused correlation's API-33 every 2 s (5 s after a minute without change); one rotating detail read every 5 s. Without browsers, API-01 every 30 s.
2. Send an initial SSE snapshot, then scoped changes and freshness heartbeats. Bind resumption and focus to the session, role epoch, opaque tab stream and selection generation. On gaps replace with a fresh snapshot.
3. Per-user detail is fetched on demand under the user's role and rate budget. Mask before delivery.
4. **The browser paces playback** of fast transitions (≥ 400 ms each, real timestamps shown), never reorders or invents them.
5. The hub is not changed for live updates.

## Alternatives considered
| Option | Why not chosen |
|---|---|
| Each browser polls the ops-api through the BFF | Load grows with tabs; 5 tabs at 1 read/s would exceed the hub's limit |
| Add SSE or WebSocket to the hub | A change to the integration engine's surface and threading for a demo concern; the brief asks for minimal backend change |
| PostgreSQL `LISTEN/NOTIFY` read by the console | The console would reach into the hub's database, breaking module and trust boundaries (ADR-0018) |
| WebSocket from BFF to browser | Two-way channel not needed; SSE reconnects by itself and passes through Caddy as plain HTTP |
| Read the hub's CloudWatch metrics | Minutes of delay, AWS only, no per-transaction detail |

## Advantages
- Load on the hub is constant and bounded, whatever the number of viewers (CTHR-08).
- No hub change; the ops-api stays the single read path.
- Native browser support; simple to test with a fake clock.

## Disadvantages
- The 3 s p95 target applies to a single focused trace at full cadence through receipt only. Status is sampled every 5 s plus cache effects. Six rotating detail calls share one 5 s slot. More focus IDs slow updates.
- Brief states can be missed. The trace can recover only facts actually recorded. Display unknown or truncated ranges explicitly.

## Consequences
- The observer schedule is a budget table (C04 §5) changed only with a test (CTS-016).
- Caddy needs `flush_interval -1` on the console route (CHG-07).

## Risks
| Risk | Mitigation |
|---|---|
| The live view feels slow (CRSK-11) | Paced playback, timeline with real times, focused-trace priority |
| The observer and users share a rate bucket if the hub's keying changes (CASM-08) | Lower the observer to 30 reads/min; CTS-016 runs against the real hub in CI |

## Technical justification
Polling once on the server and fanning out over SSE gives every viewer the same, bounded, near-real-time picture using only reads that already exist. It keeps the hub exactly as it is, which is the point of a console that demonstrates rather than changes the system.
