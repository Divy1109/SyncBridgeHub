# ADR-0016 · Spring Boot 4.2 on Java 21 with virtual threads (deviation from "Spring Boot 3")

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | NFR-13 · [09](../09-TECHNOLOGY-STACK.md) |

## Context
The brief lists "Java 21 + Spring Boot 3 (virtual threads)". As of December 2026 [verified]: Spring Boot 3.5 open-source support ended in June 2026; 4.0 open-source support ends in December 2026; 4.2 is the current line with open-source support into late 2027. Java 21 is an LTS release; Java 25 (LTS, September 2025) is also available.

## Problem
Which Spring Boot and Java versions should a project started in December 2026 use, given the brief's wording and the support windows?

## Decision
1. **Spring Boot 4.2.x** (Spring Framework 7, Jakarta EE 11, Jackson 3), managed through the Boot BOM; upgrade patch versions monthly.
2. **Java 21** (Eclipse Temurin), as the brief states; Java 25 is the planned upgrade once all libraries are verified on it.
3. **Virtual threads enabled** (`spring.threads.virtual.enabled=true`) for web requests, SQS listeners and scheduled loops. Concurrency is still bounded explicitly: Hikari pool sizes, the ERP bulkhead (10), SQS listener concurrency.
4. Library lines chosen for Boot 4: Resilience4j `resilience4j-spring-boot4` 2.4.x, Spring Cloud AWS 4.x (compatibility with Boot 4.2 to verify at S1), Flyway 11.x, Testcontainers 2.x *(verify versions at S1 and record exact versions in [09](../09-TECHNOLOGY-STACK.md))*.

## Alternatives considered
| Option | Why not chosen |
|---|---|
| Spring Boot 3.5 (brief's "Spring Boot 3") | Open-source support ended June 2026; starting a new project on it means no free security patches |
| Spring Boot 4.0 | Open-source support ends this month (December 2026) |
| Java 25 | Better virtual-thread behaviour (no pinning on `synchronized`, JEP 491 from JDK 24); deferred only until every dependency is verified; brief says 21 |
| Java 17 | Older LTS, no virtual threads |

## Advantages
- Supported versions for the project's whole build-and-demo period.
- Virtual threads simplify blocking I/O code (JDBC, HTTP, SQS long polling) without reactive APIs.

## Disadvantages
- Some third-party libraries may lag Boot 4 (Spring Cloud AWS, Salesforce Pub/Sub examples written for older stacks).
- Jackson 3 package changes (`tools.jackson`) differ from most online examples.
- On Java 21, virtual threads pin when blocking inside `synchronized`; libraries using it under I/O can reduce concurrency.

## Consequences
- The README states the deviation from "Spring Boot 3" and links this ADR.
- A dependency compatibility spike (T-1.2) runs first in Slice S1.

## Risks
| Risk | Mitigation |
|---|---|
| A required library is not Boot 4 compatible | Spike T-1.2; fallback: use the library's plain client (e.g. AWS SDK v2 SQS client directly) instead of its Spring integration |
| Virtual-thread pinning under load | JFR `jdk.VirtualThreadPinned` events checked in the load test; move to Java 25 if pinning is measured |

## Technical justification
Choosing an end-of-life framework for a new project would be a visible weakness; the brief's intent (modern Spring Boot with virtual threads on Java 21) is met by 4.2 on 21.
