# 19 · Infrastructure and Deployment

**Status:** v0.1.1 · 17 Dec 2026
**Owner role:** DevOps engineer · **Source of truth for:** environments, AWS resources and Terraform module plan, configuration defaults, CI/CD pipeline, first-time setup order, release, rollback, teardown
**Related:** [ADR-0013](adr/0013-aws-deployment-topology.md) · [ADR-0017](adr/0017-ssm-parameter-store.md) · [ADR-0020](adr/0020-ci-cd-github-oidc.md) · [07 §11](07-SYSTEM-ARCHITECTURE.md) · [16 operations](16-OBSERVABILITY-AND-OPERATIONS.md)

The [local fixture frontend](../console/README.md) runs on loopback through Vite, separately from Compose. The console's AWS deployment (image, Compose profile `console`, Caddy route, ECR repository, SSM names, deploy steps) is built but not yet deployed; [C09 §2](console/C09-CONSOLE-INFRASTRUCTURE-AND-OPERATIONS.md#2-aws-demo-stack) is its source of truth.

Design only: Terraform, Compose files, Dockerfiles and workflows are written during implementation (Slices S1 and S7) from this document.

**Local read-only window.** The [console overlay](../deploy/compose/compose.console.yaml) uses a dedicated project and volume. Run the [local steps](../console/LIVE.md). AWS remains the only org listener and writer. Do not start the all profile against this org.

## 1. Environments

| Environment | Purpose | Where | Salesforce | Data |
|---|---|---|---|---|
| `local` | Development, exploration | the owner's laptop, Docker Compose | WireMock + gRPC fake by default; DE org optional with a local `.env` (git-ignored) | Synthetic seed |
| `ci` | Automated tests | GitHub Actions runner, Testcontainers | Fakes only | Generated per test |
| `demo` | The deployed demo (Topology A) | AWS `ap-south-1` *(assumption)* | Developer Edition org | Synthetic seed |
| `prod-shaped` | Documented only (Topology B) | AWS | A production org | — |

### 1.1 Environment comparison matrix
| Aspect | local | ci | demo (A) | prod-shaped (B, documented) |
|---|---|---|---|---|
| Hub roles | `all` | per test | `all` in one container | Separate ECS services per role group |
| Database | PostgreSQL 17 container | Testcontainers PostgreSQL 17 | RDS `db.t4g.micro` single-AZ | RDS Multi-AZ + read replica |
| Queues | ElasticMQ | ElasticMQ (LocalStack weekly) | SQS FIFO + DLQs | SQS FIFO + DLQs |
| Secrets | `.env` (git-ignored) | Test values | SSM Parameter Store | SSM Parameter Store |
| TLS edge | none (HTTP on localhost) | none | Caddy + Let's Encrypt | ALB + ACM |
| ops-api auth | `local-auth` test key | test key | Salesforce-signed JWT | Same |
| Observability | Console logs, Prometheus endpoint | Test logs | CloudWatch Logs/metrics/alarms, SNS | Same + X-Ray via ADOT |
| Scaling | n/a | n/a | One instance | Autoscaling workers on queue age |
| Cost | 0 | 0 (included minutes) | ≈ US$1.2/day | ≈ 3× demo (estimate) |
| Deploy method | `docker compose up` | — | `deploy.yml` (approved) → SSM Run Command | `deploy.yml` → ECS update |

## 2. Topology A (deployed)

```mermaid
flowchart TB
    subgraph SFC["Salesforce Developer Edition"]
        ORG["Org: CDC, PE, Apex, LWC,<br/>Named Credential"]
    end
    subgraph AWS["AWS account · ap-south-1"]
        subgraph VPC["VPC 10.20.0.0/16"]
            subgraph PUB["Public subnets (2 AZ)"]
                EC2["EC2 t4g.small · AL2023 · Elastic IP<br/>IMDSv2 · SSM agent · no SSH<br/>Docker Compose:<br/>caddy :443/:80 → hub (all) :8080<br/>mock-erp :8090 (internal)"]
            end
            subgraph PRIV["Private subnets (2 AZ)"]
                RDS[("RDS PostgreSQL 17<br/>db.t4g.micro single-AZ<br/>DBs: syncbridge, erp")]
            end
        end
        SQS[["SQS FIFO: erp-commands, erp-events<br/>+ 2 DLQs"]]
        SNS(["SNS syncbridge-demo-alerts → email"])
        CW["CloudWatch Logs · metrics · alarms · dashboard"]
        SSM["SSM Parameter Store /syncbridge/demo/*"]
        ECR["ECR: syncbridge-hub, syncbridge-mock-erp, syncbridge-console"]
        S3S["S3 Terraform state (bootstrap)"]
        BUD["AWS Budgets $20 / $30"]
    end
    GH["GitHub Actions (OIDC)"] -->|assume role| AWS
    ORG -->|"Pub/Sub gRPC, REST (hub-initiated)"| EC2
    ORG -->|"HTTPS callouts :443"| EC2
    EC2 --> RDS
    EC2 --> SQS
    EC2 --> CW
    EC2 --> SSM
    EC2 --> ECR
    CW --> SNS
```

## 3. Terraform module plan

| Module | Resources (main) | Key settings |
|---|---|---|
| `bootstrap` (applied once, separate state) | S3 bucket `syncbridge-tfstate-<account>`; GitHub OIDC provider and deploy role `syncbridge-github-deploy` (T-7.2) | Versioning, encryption, public access block; native S3 locking (`use_lockfile`). The role trusts only `repo:<owner>/<repository>:environment:demo`; its policy covers the state objects, the stack's resources by `syncbridge-*` name, EC2 in the region, image push and the SSM rollout. It lives here so `destroy.yml` cannot delete the role it runs as |
| `network` | VPC, 2 public + 2 private subnets, IGW, route tables, security groups `sg-edge`, `sg-rds` | No NAT gateway (A) |
| `iam` | EC2 instance profile role | Path-scoped SSM read; SQS send/receive/delete per queue; CloudWatch put (namespace `SyncBridge` only); ECR pull |
| `ecr` | 2 repositories | Scan on push; lifecycle keep last 10 images |
| `sqs` | 4 FIFO queues with redrive | ADR-0003 settings |
| `rds` | Subnet group, parameter group (`rds.force_ssl=1`, `log_min_duration_statement=500`), instance | Encrypted, backups 7 d (1 d while the AWS account is on the free plan, which refuses more; `db_backup_retention_days`), deletion protection off for demo (snapshot optional); master password generated and kept by RDS in Secrets Manager (`manage_master_user_password`), read once by the step-9 runbook |
| `compute-ec2` | Instance (AL2023 arm64 from the public SSM AMI parameter), Elastic IP, user data (Docker, Compose plugin) | IMDSv2 required, hop limit 1 (hub, mock-erp and migrate use the host network to reach the instance role; Caddy on the bridge cannot), no public IP at launch (the Elastic IP gives one), EBS gp3 20 GB encrypted |
| `ssm` | Parameter names with placeholder values | `ignore_changes = [value]` |
| `observability` | Log groups (14 d), alarms ALR-xx, dashboard `SyncBridge-Overview`, SNS topic `syncbridge-demo-alerts` + email subscription (`alert_email` from a git-ignored `terraform.tfvars`) | 29 alarms: one per hub metric threshold (16), ALR-04 per channel and level (6), ALR-02 per DLQ (2), ALR-03, ALR-13 as a metric-math ratio, ALR-17 for RDS (2), and an EC2 status check. Missing data is not breaching. The topic is not encrypted: CloudWatch cannot publish under the AWS-managed SNS key |
| `budget` | AWS Budget `syncbridge-demo-monthly` (US$30) with forecast alerts at US$20 and US$30 (ALR-19) | To the alert topic |
| `ecs` (Topology B, not applied) | Cluster, task definitions per role group, services, ALB, ACM, VPC endpoints, autoscaling | Documented for completeness |

Written in T-3.8: `infra/terraform/bootstrap`, `modules/{network,iam,ecr,sqs,rds,compute-ec2,ssm,observability}` and the root `envs/demo` (S3 backend, partial configuration from a git-ignored `backend.hcl`). T-7.1 added the alarms, dashboard, alert topic, budget module and the deploy role. The `ecs` module of Topology B stays documented only (docs/07 §6). Runtime files: `deploy/compose/{compose.yaml, compose.local.yaml, compose.no-listener.yaml}`, `deploy/caddy/Caddyfile` (serves `/healthz` only until S6), `deploy/elasticmq/elasticmq.conf`, `syncbridge-hub/Dockerfile`, `mock-erp/Dockerfile`, `.env.example`.

## 4. Configuration

### 4.1 Profiles
`local`, `local-auth`, `demo`, plus role profiles `listener`, `consumer`, `relay`, `writer`, `reconciler`, `ops-api`, `all`. Example: demo container runs `SPRING_PROFILES_ACTIVE=demo,all`.

### 4.2 Key properties and defaults
| Property | Default | Notes |
|---|---|---|
| `syncbridge.environment` | `local` | `demo` in AWS; startup refuses `local-auth` unless `local` |
| `syncbridge.salesforce.api-version` | `v66.0` (pinned 14 Dec 2026) | Raise deliberately; every call path uses it |
| `syncbridge.listener.enabled` | `false` | `true` in the `listener` and `all` profiles |
| `syncbridge.listener.first-start` | `LATEST` | Channel without a checkpoint; an initial backfill is an operator run (API-03) |
| `syncbridge.listener.batch-size` | 100 | Pub/Sub `num_requested` |
| `syncbridge.backfill.enabled` | `false` | `true` in the `reconciler` and `all` profiles: backfill worker and gap fetcher (WF-09) |
| `syncbridge.backfill.bulk-threshold` / `page-size` / `page-attempts` | 2,000 / 2,000 / 3 | Bulk API 2.0 above the threshold; Bulk results rows per page; tries per Salesforce call |
| `syncbridge.backfill.bulk-poll` / `bulk-max-wait` / `lease` | 10 s / 30 min / 5 min | Bulk job polling; worker lease of a run or gap row |
| `syncbridge.backfill.look-back` / `initial-window` / `interval` | 5 min / 72 h / 5 s | Gap window before the last good commit (FR-04); window when no event was ever stored; worker loop delay |
| `syncbridge.recon.enabled` | `false` | `true` in the `reconciler` and `all` profiles: scheduler and repair verifier (WF-11, lease `reconciler`) |
| `syncbridge.recon.page-size` / `page-attempts` / `time-limit` | 200 / 3 / 60 min | ERP export page; tries per read on retryable errors; run limit (`RECON_TIME_LIMIT`) |
| `syncbridge.recon.settle` / `overlap` / `full-every` | 15 min / 1 h / 7 d | FR-29 settle window; incremental window starts at the last completed run − overlap; a full run when none completed within `full-every` |
| `syncbridge.recon.stuck-pending` / `repair-timeout` / `verify-interval` / `verify-batch` | 15 min / 30 min / 10 s / 20 | `STUCK_PENDING` age; a queued repair without outcome fails; FR-45 verifier loop |
| `syncbridge.recon.tick` / `lease-ttl` / `corporate-currency` | 1 min / 2 min / `INR` | scheduler tick; `reconciler` lease; currency of a single-currency org (missed-order snapshots) |
| `syncbridge.listener.lease-seconds` | 30 | renew every 10 s |
| `syncbridge.inbox.enabled` | `false` | `true` in the `consumer` and `all` profiles |
| `syncbridge.inbox.workers` | 4 | per process |
| `syncbridge.inbox.claim-batch` / `claim-lease` / `idle-poll` | 20 / 60 s / 250 ms | WF-02 |
| `syncbridge.inbox.max-attempts` | 5 | then quarantine |
| `syncbridge.inbox.retry-delays` | 10 s, 1 min, 5 min, 30 min, 2 h | per attempt (docs/13 §3.3) |
| `syncbridge.sync.integration-user-id` | — | Salesforce user ID the hub writes as (echo check, FR-05) |
| `syncbridge.relay.enabled` | `false` | `true` in the `relay` and `all` profiles |
| `syncbridge.relay.poll-millis` | 250 | idle back-off to 2,000 (`idle-max-millis`) |
| `syncbridge.relay.batch-size` / `lease` | 10 / 30 s | WF-05 |
| `syncbridge.relay.retry-initial` / `retry-max` | 1 s / 5 min | per-row send back-off |
| `syncbridge.queues.erp-commands` / `erp-events` | `syncbridge-erp-commands.fifo` / `syncbridge-erp-events.fifo` | QUE-01, QUE-03 |
| `syncbridge.erp.connect-timeout` / `read-timeout` | 2 s / 5 s | |
| `syncbridge.erp.bulkhead` | 10 | = command listener concurrency |
| `syncbridge.erp.resilience.bulkhead-max-wait` | 5 s | wait for a bulkhead slot, then `ERP_429` (local back-pressure) |
| `syncbridge.erp.resilience.retry-attempts` / `retry-first-wait` / `retry-multiplier` / `retry-jitter` | 3 / 100 ms / 4.0 / 0.2 | 1 call + 2 retries, 100 ms then 400 ms ± 20% (docs/12 §3.3); every retried attempt is written to ENT-13 |
| `syncbridge.erp.resilience.window-size` / `minimum-calls` / `failure-rate-percent` | 20 / 10 / 50 | count-based circuit window (failures: no answer, 5xx, 429) |
| `syncbridge.erp.resilience.slow-call` / `slow-call-rate-percent` | 3 s / 50 | brown-out detection |
| `syncbridge.erp.resilience.open-duration` / `half-open-calls` | 30 s / 3 | OPEN → HALF_OPEN on its own; QUE-01 is not polled while OPEN |
| `syncbridge.erp.base-url` / `api-key` | `http://localhost:8090/erp/v1` / none | env `ERP_BASE_URL` / `ERP_API_KEY` (SSM `/syncbridge/demo/erp/api-key` in AWS) |
| `syncbridge.erp.commands.enabled` | `false` | `true` in the `consumer` and `all` profiles (WF-06) |
| `syncbridge.erp.events.enabled` | `false` | `true` in the `consumer` and `all` profiles (WF-07, QUE-03 intake) |
| `syncbridge.sync.standard-pricebook-id` / `multi-currency` | none / `false` | env `SF_STANDARD_PRICEBOOK_ID` / `SF_MULTI_CURRENCY` locally; in AWS the SSM parameter `salesforce/standard-pricebook-id` (FC-41); the org's standard Pricebook2 ID for new PricebookEntry rows (a price event without it, or with the SSM placeholder, is quarantined `MAPPING_MISSING`). The standard price book must be active |
| `syncbridge.erp.commands.workers` / `max-messages` / `wait-seconds` | 10 / 10 / 20 | receive loops per process; SQS long poll |
| `syncbridge.erp.commands.retry-delays` | 30 s, 2 min, 10 min, 30 min | visibility back-off per receive count, last value repeats (docs/12 §3.3) |
| `syncbridge.queues.erp-commands-dlq` | `syncbridge-erp-commands-dlq.fifo` | QUE-02; permanent and poison commands are sent here at once |
| `syncbridge.queues.erp-events-dlq` | `syncbridge-erp-events-dlq.fifo` | QUE-04; poison ERP events are sent here at once |
| `syncbridge.erp.events.enabled` / `max-messages` / `wait-seconds` / `retry-delays` | `false` / 10 / 20 / 30 s, 2 min, 10 min, 30 min | WF-07 intake from QUE-03 into the inbox; switched on in the `consumer`/`all` profiles with T-5.3 |
| `syncbridge.dlq.ingestor.enabled` / `interval` / `max-messages` / `lease-ttl` | `false` / 5 s / 10 / 30 s | WF-12 `DlqIngestor` (lease `dlq-ingestor`); `true` in the `consumer`/`all` profiles |
| `syncbridge.saga.step-deadline` | 15 min | |
| `syncbridge.saga.sweeper.enabled` / `auto-start` | `false` / `true` | `true` in the `consumer` and `all` profiles (WF-14, lease `saga-sweeper`) |
| `syncbridge.saga.sweeper.interval` / `batch` / `lease-ttl` | 30 s / 100 / 90 s | |
| `syncbridge.writer.enabled` | `false` | `true` in the `writer` and `all` profiles (WF-08, one instance) |
| `syncbridge.writer.batch-max` | 200 | Composite Collections limit |
| `syncbridge.writer.poll` / `lease` | 500 ms / 60 s | WF-08 |
| `syncbridge.writer.retry-initial` / `retry-max` / `max-attempts` | 5 s / 5 min / 8 | per-record back-off (docs/12 §2.6) |
| share of the org maximum | 50% | seeded in ENT-09 by V11 (not a property, so every process reads one value); API-35 changes it at runtime |
| `syncbridge.governor.live-only-below-percent` / `pause-below-percent` / `resume-above-percent` | 20 / 5 / 25 | docs/13 §4.4 floors and hysteresis |
| `syncbridge.governor.limit-pause` | 15 min | `LIMIT_PAUSED` length after `REQUEST_LIMIT_EXCEEDED` (database time) |
| `syncbridge.governor.acquire-wait` | 2 s | longest wait for tokens before `GOVERNOR_NO_TOKEN`; no wait when the state forbids the lane |
| `syncbridge.governor.refresh.enabled` / `interval` / `lease-ttl` | `false` / 60 s / 120 s | `GET /limits` under lease `governor-refresh`; `true` in the `writer`/`all` profiles |
| `syncbridge.backfill.bulk-threshold` | 2,000 | records |
| `syncbridge.recon.schedule` | `0 0 21 * * *` (UTC) | cron of the daily run (WF-11); the first time after start-up is the first one taken |
| `syncbridge.ops-api.expected-issuer` / `signing-cert-pem` / `signing-cert-pem-next` | `SB_OPSAPI_EXPECTED_ISSUER` / `SB_OPSAPI_SIGNING_CERT_PEM` / — | ADR-0010 verification; in AWS from SSM `opsapi/*`; none set → every `/api/v1` request is 401 |
| `syncbridge.ops-api.local-public-key-pem` | `SB_OPSAPI_LOCAL_PUBLIC_KEY_PEM` | the developer's own test key, trusted only with profile `local-auth` (refused unless `syncbridge.environment=local`) |
| `syncbridge.ops-api.clock-skew` / `max-token-age` / `audience` | 30 s / 5 min / `syncbridge-ops-api` | docs/14 §3 |
| `syncbridge.ops-api.reads-per-minute` / `mutations-per-minute` / `max-body-bytes` | 60 / 20 / 65,536 | docs/11 §2.7 and §2.1 |
| `syncbridge.retention.schedule` | `0 0 23 * * *` (UTC) | cron of WF-17; `syncbridge.retention.enabled=true` in the `reconciler` and `all` profiles |
| `syncbridge.retention.batch-size` / `pause` / `time-limit` / `tick` / `lease-ttl` | 5,000 / 200 ms / 15 min / 1 min / 2 min | docs/10 §8 batches; lease `retention` |
| `syncbridge.retention.datasource.url` / `username` / `password` | `SB_DB_URL` / `syncbridge_retention` / `SB_DB_RETENTION_PASSWORD` | role connection for the purge (pool of 2, opened on first use); in AWS the password is SSM `db/retention-password` |
| `syncbridge.conflict.default-skew-ms` | 2,000 | per policy overrides |
| `spring.threads.virtual.enabled` | true | |

### 4.3 Container settings (Topology A)
| Container | Image | Memory | Ports | Health |
|---|---|---|---|---|
| caddy | `public.ecr.aws/docker/library/caddy:2` (Docker's official image through AWS's mirror) | 128 MB | 80, 443 published | Caddy admin off; routes `/api/v1/*` to the hub (body limit 64 KB), `/console/*` to the console (16 KB, streaming, [C09 §2](console/C09-CONSOLE-INFRASTRUCTURE-AND-OPERATIONS.md#2-aws-demo-stack)) and `/healthz` to readiness; everything else 404; adds HSTS, `nosniff` and `Cross-Origin-Resource-Policy: same-origin`, drops `Server` |
| hub | ECR `syncbridge-hub:<sha>` | 1,024 MB | 8080 internal; 8081 management (not published) | MGMT-02 |
| mock-erp | ECR `syncbridge-mock-erp:<sha>` | 512 MB | 8090 internal | `/actuator/health/readiness` |
| console (profile `console`) | ECR `syncbridge-console:<sha>` | 192 MB | 8095 on the Docker gateway only | `/console/healthz`; started only once its SSM values are set |
| migrate (one-shot) | hub image with profiles `demo,migrate` (`docker compose --profile migrate run --rm migrate`): Flyway as the migrator, no web server, no roles | 512 MB (256 MB was killed for memory on the first AWS rollout) | — | exits 0 (broken from T-6.2 until T-7.4 fixed it, FC-38; [evidence](evidence/security-2026-12-16.md)) |

## 5. First-time setup order (dependency sequence)

| # | Step | Depends on | Who |
|---|---|---|---|
| 1 | Create the Salesforce DE org; enable CDC for Account and Opportunity | — | Owner |
| 2 | Choose the ops-api host name ([22 OQ-02](22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md#oq-02)): a free DuckDNS subdomain (`<name>.duckdns.org`) | — | Owner |
| 3 | `bootstrap` Terraform: state bucket, GitHub OIDC provider and deploy role (`tofu -chdir=infra/terraform/bootstrap apply`) | AWS account | The owner (local, once) |
| 4 | GitHub environment `demo` (no required reviewer: not offered for private repositories on GitHub Free; a deploy runs only when started by hand) with variables `AWS_DEPLOY_ROLE_ARN`, `TF_STATE_BUCKET` (bootstrap outputs), `SB_DOMAIN`, and secret `ALERT_EMAIL` | 3 | Owner |
| 5 | `deploy.yml` → `terraform apply` (network, IAM, ECR, SQS, SNS, SSM names, RDS, EC2, alarms, budget) | 4 | The owner approves |
| 6 | Confirm the SNS email subscription | 5 | Owner |
| 7 | Generate the hub key pair and certificate; create the External Client App and integration user; assign `SyncBridge_Integration` | 1 | Owner |
| 8 | Put SSM values (consumer key, private key, usernames, DB passwords, ERP API key) | 5, 7 | The owner (CLI) |
| 9 | Create DB roles and databases (`syncbridge`, `erp`) with the RDS master user via an SSM session | 5, 8 | The owner (runbook) |
| 10 | Set the DuckDNS subdomain's IP to the Elastic IP (`public_ip` output) | 2, 5 | Owner |
| 11 | `deploy.yml` → build and push images → run `migrate` → start Compose (Caddy obtains the certificate) | 8, 9, 10 | The owner approves |
| 12 | Deploy Salesforce metadata (`sf project deploy start`), create the signing certificate, set the Named Credential URL to the domain, assign console permission sets | 1, 11 | Owner |
| 13 | Put the Salesforce signing certificate and org ID into SSM; restart the hub | 12 | Owner |
| 14 | Smoke test: API-01 from the LWC; activate the standard price book and put its ID into SSM `salesforce/standard-pricebook-id`, restart the hub; the mock ERP's catalogue is seeded by its migration V2; run an initial reconciliation (product/price upserts) | 13 | Owner |
| 15 | Win a test Opportunity; watch the trace | 14 | Owner |

## 6. CI/CD pipeline

```mermaid
flowchart LR
    PR["Pull request / push to main"] --> B["Build + unit + property"]
    B --> I["Repository, component, contract,<br/>API, ArchUnit, migration tests<br/>(Testcontainers)"]
    I --> F["Jest (LWC) · Terraform fmt/validate/tflint ·<br/>docs link check"]
    F --> S["Dependency-Check · Trivy (image + IaC)"]
    S --> G{"All green?"}
    G -- no --> X["Block merge"]
    G -- yes --> M["Merge (the owner)"]
    M --> D["deploy.yml (manual dispatch)"]
    D --> A{"the owner approves<br/>environment 'demo'"}
    A --> P["OIDC assume role → terraform plan"]
    P --> A2{"Approve apply"}
    A2 --> AP["terraform apply"]
    AP --> IM["Build images → push ECR (tag = SHA)"]
    IM --> MG["Run migrate container"]
    MG --> RL["SSM Run Command:<br/>compose pull && up -d"]
    RL --> SM["Smoke checks: readiness, API-01 with test token,<br/>no ALR in ALARM"]
```

| Workflow | Trigger | Jobs | Secrets used |
|---|---|---|---|
| `ci.yml` | PR, push to `main` | build-test (Java), lwc-jest, console (lint, unit, build, Chromium on fixtures, image build; CHG-09), terraform-checks, security-scans, docs-check | NVD API key (Dependency-Check speed) |
| `deploy.yml` | Manual (inputs: ref, infrastructure, rollout, allow_destroy) | `plan` → `apply` → `rollout` (images for linux/arm64 tagged with the SHA, `migrate`, Compose restart via SSM Run Command, readiness) and smoke checks; nothing is pulled from Docker Hub (since 17 Dec 2026: arm64 emulation from Ubuntu's `qemu-user-static`, Docker's built-in builder, base images from `public.ecr.aws/docker/library`, after Docker Hub's anonymous limit answered 429 to GitHub's runners four times) (`/healthz` through TLS; `/api/v1/status` without a token answers 401; no `syncbridge-demo-*` alarm in ALARM; right after the database is created ALR-17 fails this check for about 3 hours, see docs/16 §6). The environment `demo` has no protection rules (checked 17 Dec 2026), so jobs do not wait for an approval: starting the run is the approval. A plan that deletes or replaces anything fails the `plan` job, and stops the rollout, unless the run sets `allow_destroy` (FC-42); the summary lists what it would delete or replace | none for AWS (OIDC) |
| Rollout by hand (fallback) | When the workflow cannot build (e.g. Docker Hub `429` on GitHub's runners) and the images of an earlier commit are in ECR | The `rollout` job's SSM script with that commit's SHA, the Compose and Caddy files from `git archive <sha>`, `DB_HOST` from RDS and `SB_DOMAIN`; then the smoke checks by hand (`/healthz` through TLS, `/api/v1/status` 401, alarms). Used once, 17 Dec 2026 (`ce98068` onto the host FC-42 replaced) | AWS profile with the deploy role's rights |
| `destroy.yml` | Manual (type `destroy-demo`) | approve → `tofu destroy` → tagging API shows nothing tagged `Environment=demo` (only the bootstrap stack remains) | none for AWS |
| `salesforce.yml` | Manual | check-only deploy of `salesforce/force-app` with `RunLocalTests` against the DE org (environment `salesforce`) | `SF_CI_JWT_KEY` (environment secret; client ID and username are variables) |
| `nightly.yml` | Schedule (optional) / manual | failure catalogue, LocalStack parity | LocalStack auth token (if used) |

## 7. Release process
1. All slice tests and the failure catalogue green; evidence written ([17 §9](17-TESTING-STRATEGY.md#9-evidence-reports)).
2. Release notes written; version bumped (`0.MINOR.PATCH`).
3. The owner tags `v0.MINOR.PATCH` on `main` and pushes.
4. `deploy.yml` with the tag's SHA.
5. Post-deploy: smoke checks, dashboard review, one end-to-end order.

## 8. Rollback
| Change type | Rollback |
|---|---|
| Hub/mock ERP image | Re-run `deploy.yml` with the previous SHA (images retained: last 10). Safe because migrations are expand-first |
| Database migration | Forward-only. Expand/contract means the previous image still works with the expanded schema; a broken migration is fixed by a new migration. Restore from PITR only for data corruption (RB-12) |
| Salesforce metadata | Redeploy the previous tagged version of `force-app`; turn the kill switch off first if the publisher is affected |
| Configuration/policy | Reverse via ops-api (audited) or SSM previous version + restart |
| Terraform | Revert the commit and apply. Destructive plans (any deletion or replacement, e.g. of the host, RDS or queues) fail the plan step unless the run sets `allow_destroy`, which the owner approves per run (FC-42); `prevent_destroy` is not used because the demo is destroyed on purpose |

During a rollback: pause `order-saga` and `sf-write` if behaviour is suspect (WF-13), roll back, run reconciliation, resume.

## 9. Recovery
Instance loss, database restore and region issues are covered by FM-01–FM-06 ([15 §6](15-SCALABILITY-AND-RELIABILITY.md)) and RB-05, RB-06, RB-12 ([16 §7](16-OBSERVABILITY-AND-OPERATIONS.md#7-runbooks)). Key fact: Salesforce retains events 72 h, SQS 14 days, so a rebuild within 72 h loses nothing; beyond that, the backfill path recovers.

## 10. Teardown and cost control
- `destroy.yml` after each demo period; verification step lists remaining resources (only the bootstrap stack expected: state bucket, OIDC provider, deploy role, all free).
- AWS Budgets alarms at US$20 and US$30; Cost Explorer check monthly (RB-15).
- Optional: RDS snapshot before destroy if demo data should persist (storage cost noted).

## 11. Local development
- Prerequisites: JDK 21, Docker, Node (for LWC Jest), Salesforce CLI (only for org work), Terraform (only for infra work).
- `docker compose --env-file .env -f deploy/compose/compose.yaml -f deploy/compose/compose.local.yaml up` (after `./mvnw -DskipTests package`, with `.env` copied from `.env.example` and filled with test values) starts PostgreSQL, ElasticMQ (queues created at start), WireMock (Salesforce stubs), mock ERP and the hub with profile `local,local-auth,all`.
- `scripts/ops-token.sh <role> <key.pem>` mints a local ops-api token (RS256, 5 minutes) for `sb-viewer`, `sb-operator` or `sb-admin` with the developer's own test key, kept outside the repository; its public half goes to the hub as `SB_OPSAPI_LOCAL_PUBLIC_KEY_PEM`.
