# ADR-0018 · Module boundaries and layering enforced with ArchUnit

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | NFR-13, NFR-16 · [07 §5.1–5.2](../07-SYSTEM-ARCHITECTURE.md) · [18](../18-PROJECT-STRUCTURE-AND-STANDARDS.md) · ADR-0001 |

## Context
ADR-0001 keeps all roles in one deployable, so boundaries are not enforced by the network. The brief asks for "Adapter/ports (`ErpClient` port, `SalesforceGateway` port, hexagonal layout)".

## Problem
How do we keep module ownership (one schema per module), the allowed dependency graph and hexagonal layering true as the code grows?

## Decision
ArchUnit tests in `syncbridge-hub/src/test/java/dev/syncbridge/architecture/` run in every build and fail it on violation:
1. **Module dependency graph** exactly as in [07 §5.1](../07-SYSTEM-ARCHITECTURE.md): `* → platform`; `ingest → messaging`; `sync → messaging, saga, erp, sfwriter`; `saga → messaging, erp, sfwriter`; `erp → messaging`; `recon → sync, erp, sfwriter, messaging`; `salesforce → ingest.port, sfwriter.port, recon.port`; `ops → <module>.application`; nothing depends on `ops`; no cycles (slices rule).
2. **Cross-module access only through `api` and `port` packages**: other modules may use `<module>.api` (application service interfaces, commands, DTOs) and implement `<module>.port`; never `domain` internals or `adapter`.
3. **Layering inside a module**: `domain` depends on nothing but the JDK and `platform.domain`; `application` → `domain`, `port`; `adapter` → `application`, `port`, frameworks. Spring annotations are forbidden in `domain`.
4. **Persistence ownership**: classes that use `JdbcClient` live only in `<module>.adapter.persistence`, and SQL text may reference only the module's own schema (checked by a custom ArchUnit condition scanning string constants for `<schema>.` prefixes).
5. **Salesforce access**: only `salesforce` may depend on the HTTP/gRPC client libraries for Salesforce; every public call path passes through `SfRateGovernor`.
6. **Time**: `java.time.Instant.now()`/`LocalDateTime.now()` are forbidden outside `platform` (use the `Clock` port).

## Alternatives considered
| Option | Why not chosen |
|---|---|
| Spring Modulith verification | Good fit for module detection, but its conventions (internal sub-packages, named interfaces) and its event publication registry overlap with our own outbox and hexagonal layout; ArchUnit rules are explicit and smaller |
| Maven multi-module per hub module | Strong compile-time boundaries, but 10+ modules and POMs for one developer; slows the build; can be adopted later if ArchUnit rules prove insufficient |
| Code review only | Easy to miss a violation as the code grows |
| jMolecules | Adds annotations everywhere for the same checks |

## Advantages
- Violations fail fast with a readable message naming the rule.
- Rules double as executable documentation of [07](../07-SYSTEM-ARCHITECTURE.md).

## Disadvantages
- Rules need maintenance when the graph changes intentionally (an ADR change first).
- The SQL-schema check is heuristic (string scanning).

## Consequences
- Changing the dependency graph requires updating 07 §5.1, this ADR and the ArchUnit test in the same commit.

## Risks
| Risk | Mitigation |
|---|---|
| Rules silently stop matching after a package rename | Each rule asserts it matched at least one class (`allowEmptyShould(false)`) |

## Technical justification
In a single deployable, automated architecture tests are the cheapest reliable way to keep the boundaries that make a later split (ADR-0001) possible.
