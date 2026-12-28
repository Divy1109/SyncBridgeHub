# 18 · Project Structure and Engineering Standards

**Status:** v0.1.1 · 17 Dec 2026
**Owner role:** Staff engineer · **Source of truth for:** repository layout and directory rules, package structure, naming, coding standards, in-code documentation, Git, commit and pull-request conventions, review checklist, versioning
**Related:** [07 §5](07-SYSTEM-ARCHITECTURE.md) · [ADR-0018](adr/0018-module-boundaries-archunit.md)

## 1. Repository layout (single repository)

```text
SyncBridge/
├── README.md                    # what it is, how to run, links to docs/00
├── pom.xml                      # Maven parent: versions, plugins, modules
├── mvnw, .mvn/                  # Maven wrapper
├── syncbridge-hub/              # the hub (one deployable, ADR-0001)
│   ├── pom.xml
│   ├── Dockerfile               # (written in S1)
│   └── src/
│       ├── main/java/dev/syncbridge/
│       │   ├── SyncBridgeApplication.java
│       │   ├── platform/  ingest/  sync/  saga/  messaging/
│       │   └── erp/  sfwriter/  salesforce/  recon/  ops/
│       ├── main/resources/
│       │   ├── application.yaml, application-<profile>.yaml
│       │   └── db/migration/    # Flyway V<n>__*.sql, R__*.sql
│       └── test/
│           ├── java/dev/syncbridge/<module>/…   # tests mirror packages
│           ├── java/dev/syncbridge/architecture/ # ArchUnit rules
│           ├── java/dev/syncbridge/fixtures/     # builders, test data
│           └── resources/recorded/               # scrubbed recordings
├── mock-erp/                    # simulated ERP (own DB `erp`)
│   ├── pom.xml, Dockerfile
│   └── src/main/java/dev/syncbridge/mockerp/{api,domain,persistence,outbox,chaos}/
├── contracts/
│   ├── messages/<Type>.v<N>.schema.json       # MSG-01..13
│   ├── openapi/ops-api.v1.yaml                # generated snapshot, compared in CI
│   └── pubsub/PROTO_PIN.md                    # pinned Pub/Sub proto commit
├── salesforce/                  # SFDX project
│   ├── sfdx-project.json
│   ├── config/project-scratch-def.json (if scratch orgs are used)
│   └── force-app/main/default/
│       ├── classes/  triggers/  lwc/  objects/  customMetadata/
│       ├── permissionsets/  customPermissions/
│       └── namedCredentials/  externalCredentials/
├── infra/terraform/
│   ├── bootstrap/               # state bucket (applied once)
│   ├── modules/{network,compute-ec2,ecs,rds,sqs,observability,iam,ecr,ssm,budget}/
│   └── envs/demo/               # root module for Topology A (B documented as a variant)
├── deploy/
│   ├── compose/{compose.yaml, compose.local.yaml, compose.no-listener.yaml}
│   └── caddy/Caddyfile
├── console/                     # Mock ERP and Hub web apps, shared schemas, development fixtures and e2e tests (docs/console/C04 §8)
├── load-tests/k6/               # NT-04 scripts
├── scripts/docs_check.py        # documentation gate G2–G8 (run by CI)
├── scripts/{erp-admin.sh, hub-api.sh}   # by-hand scenario calls to the AWS ERP and hub (scenario-test-guide.md §2)
├── config/                      # scanner configuration (Dependency-Check suppressions)
├── .github/
│   ├── workflows/{ci.yml, deploy.yml, destroy.yml, salesforce.yml}
│   ├── dependabot.yml
│   └── pull_request_template.md
└── docs/
    ├── 00-MASTER-DOCUMENTATION-INDEX.md … 26-DESIGN-REVIEW-AND-AUDIT-REPORT.md
    ├── adr/                     # ADR-0001…
    ├── console/                 # PROPOSED console design package C00–C11
    ├── evidence/                # measured results (17 §9)
    ├── incidents/               # post-incident reviews
    └── sources/                 # frozen inputs (the brief), never edited
```

## 2. Directory rules

| Directory | Responsibility | Belongs here | Must not be here | May depend on | Boundary |
|---|---|---|---|---|---|
| `syncbridge-hub/src/main/java/dev/syncbridge/<module>` | One module's code | `api`, `application`, `domain`, `port`, `adapter` packages | Another module's tables or adapters | Modules allowed by [07 §5.1](07-SYSTEM-ARCHITECTURE.md) | ArchUnit |
| `…/platform` | Shared technical services | Security, clock, leases, flows, audit, errors, masking, correlation | Business rules of any module | JDK, Spring | Everyone may use it; it uses no module |
| `…/resources/db/migration` | Hub schema | Flyway SQL, one concern per file | Data fixes mixed with DDL; test data | — | Run by `syncbridge_migrator` only |
| `src/test/…/fixtures` | Test data builders | Synthetic data | Real customer data | Domain types | Tests only |
| `src/test/resources/recorded` | Recorded external payloads | Scrubbed recordings + README | Tokens, real personal data | — | Reviewed before commit |
| `mock-erp/` | ERP simulator | Its API, DB, outbox, chaos | Hub code (no shared Java module except contracts) | `contracts/` | Separate deployable |
| `contracts/` | Interface definitions | JSON Schemas, OpenAPI snapshot, proto pin | Implementation code | — | Changes need both sides' tests |
| `salesforce/force-app` | Salesforce metadata | Apex, LWC, objects, permission sets, credentials metadata (no secrets) | Certificates' private keys, org IDs hard-coded in code | Salesforce platform | Deployed with `sf` CLI |
| `infra/terraform` | AWS resources | Modules and the demo root | Secret values, `*.tfvars` with real emails (git-ignored) | AWS provider | Applied only via `deploy.yml` (or by the owner locally with approval) |
| `deploy/` | Runtime composition | Compose files, Caddyfile | Secrets (read from SSM/.env at runtime) | Images | — |
| `.github/` | Automation | Workflows, Dependabot, PR template | Long-lived AWS keys | OIDC role | The owner approves deploy jobs |
| `docs/` | Documentation | This package and its successors | Generated build output | — | Links and IDs checked by `scripts/docs_check.py` |

## 3. Package structure inside a hub module

Example `saga`:
```text
dev/syncbridge/saga/
├── package-info.java                 # ownership, schema, allowed dependencies
├── api/                              # what other modules may call
│   ├── SagaQueries.java              # read API for ops
│   └── SagaCommands.java             # retry, force compensation
├── application/
│   ├── SagaOrchestrator.java         # advances sagas; implements erp.port.CommandOutcomeListener
│   ├── OrderSagaStarter.java
│   └── SagaTimeoutSweeper.java
├── domain/
│   ├── OrderSaga.java                # steps, compensations, pivot (pure)
│   ├── SagaState.java                # State pattern (brief §2.7)
│   ├── SagaStep.java, StepOutcome.java
│   └── OrderSagaContext.java
├── port/
│   └── SagaRepository.java
└── adapter/
    └── persistence/JdbcSagaRepository.java
```
`api` holds interfaces and immutable records; `domain` is framework-free; `application` holds transactional services; `adapter` holds Spring/JDBC/HTTP/SQS code. Callee-owned callback ports: `erp.port.CommandOutcomeListener`, `sfwriter.port.SfWriteOutcomeListener` (implemented by saga and sync).

## 4. Naming conventions
| Item | Convention | Example |
|---|---|---|
| Java packages | `dev.syncbridge.<module>.<layer>` | `dev.syncbridge.sync.domain` |
| Classes | Nouns; role suffixes `…Service`, `…Repository`, `…Adapter`, `…Listener`, `…Policy`, `…Strategy` | `LastWriterWinsStrategy` |
| brief class names | Kept where the brief names them | `InboxService`, `OutboxPublisher`, `OutboxRelay`, `ReplayCheckpointStore`, `GapDetector`, `OrderSaga`, `SagaOrchestrator`, `ConflictResolver`, `FieldPolicyRepository`, `SfRateGovernor`, `ReconciliationJob`, `DlqReplayService`, `AbstractIdempotentConsumer`, `TransformerRegistry`, `CanonicalOrder` |
| Records/DTOs | `…Request`, `…Response`, `…View` (ops), `…Command`/`…Event` (messages) | `ConflictResolutionRequest` |
| Tables/columns | `snake_case`, singular tables | `saga_step_log.command_id` |
| Config properties | `syncbridge.<module>.<setting>` kebab-case | `syncbridge.governor.share-percent` |
| Metrics | `syncbridge.<area>.<thing>.<unit>` | `syncbridge.inbox.oldest.age.seconds` |
| Message types | PascalCase verbs (commands) / past tense (events) | `ReserveStock`, `SalesOrderStatusChanged` |
| Error codes | `UPPER_SNAKE` internal; `kebab-case` problem codes | `ERP_OUT_OF_STOCK` / `invalid-state` |
| Tests | Class `<Subject><Kind>Test/IT/Property`; method states the failure proved | `ListenerLeadershipIT.singleActiveListenerAndFencedTakeover` |
| Apex | `PascalCase` classes, trigger per object `<Object>Trigger`, handler `<Object>TriggerHandler` | `OpportunityTriggerHandler` |
| LWC | `camelCase` folder names | `syncMonitor` |
| Salesforce metadata | Prefix `SB_` for fields/objects, `SyncBridge_` for permission sets | `SB_Sync_Status__c` |
| Terraform | `snake_case` resources, `syncbridge-<env>-<thing>` names | `syncbridge-demo-alerts` |
| Branches | `<type>/<slice>-<short-desc>` | `feat/s3-order-saga` |

## 5. Coding standards
- **Layering and boundaries** per ADR-0018; no cross-module repository use.
- **Constructor injection only**; no field injection; beans are package-private where possible.
- **Records** for immutable data; no setters in domain types; no Lombok.
- **Nulls:** `Optional` only as a return type; parameters non-null by default (`@NullMarked` package annotations with JSpecify, supported by Spring Framework 7).
- **Transactions:** `@Transactional` only on `application` services; never on controllers, adapters or domain; `REQUIRES_NEW` only for `MessageFailureRecorder`; no external calls inside a transactional method (CR-07, enforced by review and an ArchUnit rule forbidding HTTP/SQS client types in `@Transactional` classes).
- **Time and money:** `Clock` port only; `Money(long minor, Currency)` type, no `double`.
- **Exceptions:** domain exceptions carry an error code from the catalogue ([13 §3.2](13-BUSINESS-LOGIC-AND-WORKFLOWS.md#3-error-classification-and-propagation)); adapters translate external errors into classified exceptions; one `ApiExceptionHandler` maps to RFC 9457.
- **Logging:** SLF4J with structured key-values; no string concatenation of payloads; no logging of secrets or full payloads above DEBUG.
- **Concurrency:** virtual threads; explicit bounded executors; no `synchronized` around I/O (pinning on Java 21), and no blocking call inside a `ConcurrentHashMap` or Caffeine compute or loader, which run under a monitor too (use `ReentrantLock`, an async cache, or fetch then `putIfAbsent`; TS-114 found the pinning deadlock); locks via the database.
- **Configuration:** typed `@ConfigurationProperties` per module with validation; defaults documented in [19](19-INFRASTRUCTURE-AND-DEPLOYMENT.md).
- **JSON:** Jackson 3; unknown properties ignored on inbound messages, rejected on ops-api requests; default typing off.
- **SQL:** named parameters; every claim query has `ORDER BY` and `SKIP LOCKED`; SQL text lives next to the repository method, not in a shared file.

## 6. In-code documentation
| Where | What is required |
|---|---|
| `package-info.java` per module | Purpose, owned schema and tables, allowed dependencies, link to the ADRs and doc sections |
| Ports and `api` interfaces | Javadoc on every method: contract, idempotency, transactions, exceptions |
| Domain classes with rules | Javadoc naming the business rule (`BR-xx`) or requirement (`FR-xx`) |
| Non-obvious code | A short comment explaining **why**, with the ADR/RC/INV reference (e.g. `// RC-05: fence stale leaders`) |
| Flyway migrations | Header comment: purpose, related ENT-xx, expand/contract phase |
| Tests | The method name states the failure; a one-line comment links the FC/TS ID |
| TODOs | Not allowed without an issue reference (`TODO(#12): …`) |
| Generated docs | OpenAPI snapshot in `contracts/openapi`, compared in CI |

## 7. Git workflow and commits
- **Trunk-based:** `main` always releasable; one commit per task, checked by CI. Slices end with an annotated tag and a release.
- **Conventional Commits with a module scope**: `feat(saga): compensate reservation before cancel`, `fix(ingest): fence checkpoint writes by leader epoch`, `docs(adr): propose ADR-0021 redis governor`, `test(recon): prove in-flight exclusion`, `chore(infra): …`.
- Documentation affected by a behaviour change changes in the same commit.
- Commit body: what changed, why, how verified (commands and results).
- Never commit: `.env*`, `*.tfvars` with personal data, keys/certificates, recorded payloads that were not scrubbed.

## 8. Pull requests
PR template headings: **Summary** (what and why) · **Requirements** (FR/NFR/UC IDs) · **Design references** (docs/ADRs touched) · **Tests** (TS/FC added or changed, results) · **Docs updated** · **Risk and rollback** · **Screenshots** (LWC changes, synthetic data only). Size guideline: ≤ 400 changed lines excluding tests and generated files. CI must pass.

## 9. Code review checklist
- [ ] Module boundaries respected; ArchUnit green; no new cross-module dependency without an ADR.
- [ ] No external call inside a transaction; claims commit before calls (CR-07).
- [ ] Every new handler is idempotent and names its dedup key.
- [ ] Ordering preserved (head-of-key/group rules not bypassed).
- [ ] Errors classified with a catalogue code; terminal states visible to operators.
- [ ] Nothing correctness-critical is cached (ADR-0019 "never cached" list).
- [ ] SQL: parameters, `ORDER BY` + `SKIP LOCKED` on claims, indexes exist for new queries, lock order respected ([13 §2.2](13-BUSINESS-LOGIC-AND-WORKFLOWS.md#2-concurrency-rules-and-lock-hierarchy)).
- [ ] Money in minor units; time from the `Clock` port.
- [ ] Logs carry correlation IDs; no PII or secrets; metrics bounded in cardinality.
- [ ] Tests named for the failure; failure catalogue updated when a new failure mode appears.
- [ ] Docs updated in the same change.
- [ ] Security: role checks for new endpoints; masking for viewers; input limits.

## 10. Versioning and releases
- One version for the repository: `0.MINOR.PATCH` until v1.0; MINOR for each completed task or feature, PATCH for fixes and docs-only changes.
- Git tags `v0.MINOR.PATCH` at slice completions.
- Images tagged with the commit SHA and, for tagged releases, the version.

## 11. Salesforce code standards
- One trigger per object, logic in a handler class; bulk-safe (no SOQL/DML in loops); `with sharing` by default; `without sharing` only with a comment explaining why (none planned).
- Tests: `@IsTest` classes with factories, bulk (200) and negative cases, `Test.startTest()/stopTest()` around event publishing; assert on published events (`Test.getEventBus().deliver()`).
- No hard-coded IDs or URLs; Named Credentials only; custom metadata for settings.
- LWC: no business logic; all server calls through Apex; Jest tests for each component; accessible labels.

## 12. Terraform standards
- Modules small and single-purpose; variables typed and validated; outputs documented.
- `terraform fmt`, `validate`, `tflint` in CI; `trivy config` for IaC misconfiguration.
- Tags on every resource: `project = syncbridge`, `env`.
- State in the bootstrap S3 bucket with native locking; no local state committed.
