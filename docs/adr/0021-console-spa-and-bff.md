# ADR-0021 · Interactive console: a React single-page app and a TypeScript backend-for-frontend in one container

| Field | Value |
|---|---|
| Status | Accepted for the local integration only · 17 Dec 2026 · AWS changes excluded |
| Date / stage | 17 Dec 2026 · console design baseline (CS0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | [C01](../console/C01-CONSOLE-OVERVIEW.md) · [C04](../console/C04-CONSOLE-ARCHITECTURE.md) · CNFR-11, CNFR-13 · COQ-02 · [ADR-0001](0001-modular-hub-monolith.md) · [ADR-0013](0013-aws-deployment-topology.md) |

## Context
The owner wants one interactive console that shows the hub's existing behaviour, with an ERP interface and a hub interface, and a playground that joins Salesforce, the hub and the ERP. Constraints from the brief: keep the backend and business logic intact, reuse APIs, add backend support only where something cannot be reached safely, no new messaging systems or unnecessary services. The ERP's admin API and its key must stay on a server. The ops-api only accepts tokens it can verify (ADR-0010). The demo host is a t4g.small with 2 GiB and already carries 1,664 MB of container limits ([19 §4.3](../19-INFRASTRUCTURE-AND-DEPLOYMENT.md#43-container-settings-topology-a)).

## Problem
What is the console made of, and where does its server-side part live?

## Decision
1. One new codebase, `console/`, with npm workspaces: `web` (React + TypeScript + Vite), `bff` (Node.js active LTS + Fastify + TypeScript) and `shared` (types and zod schemas).
2. One container image, `syncbridge-console`: the BFF serves the built web app as static files under `/console/` and the console API under `/console/api/v1`.
3. The browser talks only to the BFF. The BFF talks to the org (as the signed-in user), the hub's ops-api, the mock ERP, and in local mode Toxiproxy, through allow-listed adapters.
4. Ship two independent applications at `/console/erp` and `/console/hub` in the first usable milestone. Each owns its navigation, worklists, deep links, forms, details and failure boundaries. `/console/playground` later composes their record components alongside a Salesforce panel. Lightning remains native. No application depends on another application's routing state.
5. One deployment and session keep operations small. Separate releases and authentication would require another decision. The console has no database. Proposed quota history stays with the Hub governor.

## Alternatives considered
| Option | Why not chosen |
|---|---|
| BFF in Java 21 / Spring Boot, as the hub | Same language as the hub and its security libraries, but ≈ 300–400 MB per JVM: the demo host would likely need a t4g.medium; two languages exist anyway because the web app is TypeScript. Remains the fallback if the owner prefers one server language (COQ-02) |
| Console endpoints inside the hub (a new `console` module) | Puts ERP admin access and Salesforce user sessions inside the integration engine; breaks "nothing depends on ops" and widens the hub's attack surface; ties console releases to hub releases |
| Static web app calling the ops-api and ERP directly | ERP admin API and key in the browser; no way to sign ops-api tokens in a browser safely |
| Next.js full-stack app | Brings a second server framework and rendering model; the BFF is a small API, and a static app is enough |
| Separate builds and deployments for ERP and Hub | Useful for separate release owners. In this demo it duplicates release, routing and session work with no independent operating team. Revisit if availability targets diverge. |
| Extend the LWC Sync Monitor | Lives inside Salesforce, cannot show the ERP side or reach the ERP admin API, and every call costs org API calls |

## Advantages
- Smallest footprint that keeps secrets server-side: one process, about 100–160 MB *(estimate)*.
- One language across the console; types shared between browser and server.
- Same origin for app and API: strict cookies, no CORS.
- Existing business workflows stay intact. C05 §6 lists the integration and trust changes, including governed delegated access.

## Disadvantages
- A second runtime (Node) and package ecosystem in the repository, with its own CI job and supply-chain risk (CTHR-13).
- Engineers need TypeScript as well as Java.

## Consequences
- New folder `console/`, CI job, Dependabot ecosystem, ECR repository and Compose service (CHG-07, CHG-09).
- docs/09 gains a console section; docs/18 shows the folder; docs/19 the container.

## Risks
| Risk | Mitigation |
|---|---|
| Memory on the demo host (CRSK-02) | 192 MB limit, measured in CT-6.4; COQ-07 options |
| npm supply chain (CRSK-08) | Lockfile, `npm ci`, few runtime dependencies, Dependabot, Trivy, distroless image |

## Technical justification
Keeping ERP administration and signing keys server-side requires a trusted intermediary. One proposed Node process can serve the application assets and BFF from the same origin. Host fit, cost and proxy reachability still require proof in CT-6.4.
