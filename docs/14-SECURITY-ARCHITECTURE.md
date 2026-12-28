# 14 · Security Architecture

**Status:** v0.1.0 · 12 Dec 2026
**Owner role:** Security architect · **Source of truth for:** authentication, authorisation, the integration user's privileges, network controls, secrets handling and rotation, data protection and masking, the STRIDE threat model (THR-xx), accepted security risks
**Related:** [ADR-0009](adr/0009-salesforce-jwt-bearer-auth.md) · [ADR-0010](adr/0010-ops-api-jwt-named-credential.md) · [ADR-0017](adr/0017-ssm-parameter-store.md) · [05 §3.3](05-PRODUCT-REQUIREMENTS.md#3-actors-roles-and-permissions) · [07 §12 trust boundaries](07-SYSTEM-ARCHITECTURE.md) · [17 testing](17-TESTING-STRATEGY.md)

**Console issuer opt-in.** Only a Hub configured with a dedicated RSA public key and expected org accepts `syncbridge-console`, and only where `syncbridge.environment` is `local` (a local console window) or `demo` (the console beside the AWS hub, C09 §2); any other environment refuses to start. An unset or placeholder key leaves the issuer off. RS256 tokens last at most two minutes. For `syncbridge-ops-api`, the subject grants the role and actor and name must match the headers. A single different audience, `syncbridge-console-governor`, requires subject `console-service` and a Salesforce actor ID. It grants no operator access. See [C06](console/C06-CONSOLE-SECURITY.md) for session and logout controls.

## 1. Objectives, principles and data classification

**Objectives (from the brief):** OAuth JWT bearer flow with a certificate; dedicated least-privilege integration user; secrets in SSM; ops-api behind Spring Security with signed JWT and roles; PII masked in logs; RDS and SQS encrypted; no static AWS keys; security tests (Dependency-Check, Trivy, ZAP, permission-set review).

**Principles:** deny by default; least privilege for every identity (Salesforce user, IAM roles, database roles); no long-lived secrets where a federated or signed alternative exists; defence in depth (Apex check + ops-api check; network + auth); everything an operator does is audited; data minimisation (sync only what the ERP needs).

| Class | Examples | Where | Controls |
|---|---|---|---|
| Secret | Hub private key, consumer key, DB passwords, ERP API key | SSM SecureString | KMS, IAM path scope, never logged |
| Personal / confidential | Shipping addresses (may belong to sole traders), Salesforce user IDs and usernames in audit | Inbox payloads, sync record group state, conflict cases, audit | Masked for viewers and in logs; retention limits ([10 §8](10-DATABASE-DESIGN.md#8-data-retention-strategy)); encrypted at rest |
| Business confidential | Order lines, prices, stock | Saga context, ERP DB | Encrypted at rest; operator access |
| Internal | Metrics, correlation IDs, statuses | CloudWatch, ops-api | Authenticated access |
| Public | Health endpoints (no details) | Edge | No data |

All data in the project is synthetic (brief rule).

## 2. Salesforce authentication and the integration user

| Control | Design |
|---|---|
| Flow | OAuth 2.0 JWT bearer through External Client App `SyncBridge Hub` (ADR-0009); scope `api` only; no refresh token |
| Certificate | RSA 2048, 1-year validity, private key only in SSM; expiry alarm 30 days ahead; rotation RB-09 with overlap |
| User | Dedicated integration user (API-only profile/licence where available); no interactive login; MFA not applicable to API-only users (verify org policy) |
| Login IP ranges | Restricted to the Topology A Elastic IP (and the NAT/egress IPs in Topology B) on the integration user's profile *(recommended hardening; verify that JWT logins honour profile IP ranges in the org)* |
| Permission set `SyncBridge_Integration` | Object: Read Account, Opportunity, OpportunityLineItem, Product2, Pricebook2, PricebookEntry; Create/Edit Product2 and PricebookEntry (ERP-owned master data); Edit Pricebook2, without Create or Delete, because Salesforce refuses a new PricebookEntry in a price book the user can only read (FC-43, approved by the owner 17 Dec 2026); Edit Account and Opportunity limited by field-level security. Field: Edit only `SB_*` fields, Account `Shipping*`; Read on fields in snapshots and reconciliation, including `Opportunity.AccountId` (FC-54, approved by the owner 20 Dec 2026); `IntegrationFieldAccessTest` fails when a queried field is not granted. System: API Enabled (from the API-only profile; the `SalesforceAPIIntegrationPsl` licence refuses it in a permission set), View Setup and Configuration with its prerequisite View Roles and Role Hierarchy (both read-only; `GET /limits` for the governor, ADR-0011, added 17 Dec 2026), subscribe to CDC through View All on Account and Opportunity, Read on the platform event. **Not granted:** Modify All Data, View All Data (beyond the objects above), Customize Application, Manage Users, Author Apex |
| Permission sets `SyncBridge_Monitor_Viewer`, `_Operator`, `_Admin` | The Sync Monitor role's custom permission, its ops-api principal, the `SyncMonitorController` class and the `Sync_Monitor` tab (ADR-0010); **Read only** on the `SB_*` fields of Account and Opportunity (ERP IDs, ERP order status, sync status and message, last sync time, correlation ID), shown in a read-only "SyncBridge" section of the Account and Opportunity layouts (approved by the owner 17 Dec 2026); **read only** on `Product2.SB_ERP_Product_Id__c`, which the console reads as the signed-in user before it creates a sale and never infers from the product code (approved by the owner 20 Dec 2026). No edit on any `SB_*` field: only the integration user and the Apex trigger (`PENDING`, BR-12) write them |
| Sharing | Integration user owns no records; access to Accounts/Opportunities through "View All" on those two objects only (needed for reconciliation), documented as the one broad grant |
| Review | Permission-set review checklist in Slice 7 (brief §2.11), recorded in `docs/evidence/` |

## 3. ops-api authentication

| Check | Rule |
|---|---|
| Transport | HTTPS only at the edge (Caddy/ALB), TLS 1.2+, HSTS `max-age=31536000`; HTTP port 80 only redirects (and serves ACME challenges) |
| Token | `Authorization: Bearer` JWT, RS256 only (`alg: none` and HS* rejected) |
| Signature | Verified against the Salesforce signing certificate(s) from SSM (current and next, ADR-0010) |
| Claims | `iss` = expected org ID; `aud` = `syncbridge-ops-api`; `exp` in the future; `nbf` ≤ now; `iat` ≥ now − 5 min; 30 s skew tolerance; `sub` ∈ {`sb-viewer`, `sb-operator`, `sb-admin`} |
| Failure | `401 unauthenticated`, no reason in the body (reason logged at INFO with correlation ID) |
| Local development | Profile `local-auth` accepts a test key; the application refuses to start with `local-auth` when `syncbridge.environment != local` |
| Management endpoints | Only liveness/readiness through the edge, no details; Prometheus only on the local management port |

## 4. Authorisation and the LWC

Defence in depth, three layers:

1. **LWC (presentation only).** Buttons render only if Apex reports the user's custom permissions (`SyncBridge_Viewer/_Operator/_Admin`). This is convenience, not security.
2. **Apex `SyncMonitorController` (`with sharing`).** Every `@AuraEnabled` method checks `FeatureManagement.checkPermission(...)` for the required custom permission before any callout; denies with an `AuraHandledException`. It builds requests itself: the LWC names a method and path, which must match a route of the docs/11 §3 table mirrored in Apex (with the route's least role) and a safe-path pattern, or the call is refused before any callout; it never supplies a URL, an endpoint or headers. Apex sets `X-SB-Actor-*`, `X-Correlation-Id` and `Idempotency-Key`. Callouts use only `callout:SyncBridge_OpsApi`.
3. **ops-api.** Role from the JWT `sub`; one route table (`ops.domain.OpsRoutes`, method + path → roles) per [05 §3.3](05-PRODUCT-REQUIREMENTS.md#3-actors-roles-and-permissions) builds the filter chain's rules, and TS-016 checks it against the inventory in [11 §3](11-API-SPECIFICATION.md#3-api-inventory) (T-6.2); `anyRequest().denyAll()` for unmapped routes; masking for viewers in the response layer; per-principal rate limits.

The JWT `sub` is computed in Salesforce from the same custom permissions layer 2 checks, highest role first (ADR-0010 amendment, 17 Dec 2026), so layers 2 and 3 see the same role. The External Credential principal, granted by the same permission set, only decides whether a user may call at all; a user with a principal but no custom permission sends `sub` = `none`, which the hub refuses. The Slice 6 test matrix checks all three roles end to end.

Data-level authorisation: SyncBridge is single-tenant (one org, one ERP); there is no per-record ownership in the hub. Salesforce record visibility for end users is unaffected (the LWC reads only hub data through the ops-api).

## 5. Network security

| Layer | Topology A (deployed) | Topology B (documented) |
|---|---|---|
| Inbound internet | EC2 SG: 443 and 80 from `0.0.0.0/0` (Salesforce callout IP ranges are broad and change); no 22 | ALB SG: 443 only; tasks accept traffic only from the ALB SG |
| Administration | SSM Session Manager (IAM-authenticated, logged); mock ERP admin via SSM port forwarding | ECS Exec (logged) |
| Database | RDS in private subnets, SG inbound 5432 only from the EC2 SG; `rds.force_ssl = 1`; not publicly accessible | Same, from task SGs |
| Egress | EC2 in a public subnet egresses directly (Salesforce, AWS APIs, Let's Encrypt) | Private subnets; VPC endpoints for SQS, SSM, ECR, Logs, S3; NAT only if Salesforce egress requires it (it does: Salesforce is internet-hosted → one NAT, cost noted) |
| Instance | IMDSv2 required, hop limit 1 (containers cannot reach metadata unless granted), AL2023 automatic security updates, EBS encrypted | Fargate platform patches |
| Containers | Non-root user, read-only root filesystem, `no-new-privileges`, CPU/memory limits; Caddy is the only container with published ports; hub and mock ERP on an internal Docker network | Same task-level settings |
| Edge headers | Caddy: HSTS, `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`, request body limit 64 KB, only `/api/v1/*` and `/actuator/health/*` proxied; everything else 404 | ALB rules equivalent |

## 6. Secrets management and rotation

Storage and access are defined in [ADR-0017](adr/0017-ssm-parameter-store.md). Rules: no secret in Git, images, Terraform state, CI logs or application logs; `.env` files for local use are git-ignored and never read by tooling that publishes content.

| Secret | Rotation | Runbook | Downtime |
|---|---|---|---|
| Hub Salesforce certificate/private key | Yearly or on suspicion | RB-09 (upload new cert to ECA, update SSM, restart, remove old cert) | None (overlap) |
| Salesforce signing certificate for ops-api | Yearly or on suspicion | RB-10 (create new cert in Salesforce, add as `-next` in SSM, switch External Credential, remove old) | None (hub accepts both) |
| Database passwords (`syncbridge_app`, `migrator`, `retention`, `erp_app`) | Every 90 days *(proposed)* or on suspicion | RB-11 (`ALTER ROLE … PASSWORD`, update SSM, restart) | Seconds per restart |
| ERP API key | With DB passwords | RB-11 | Restart both |
| GitHub environment secret (Salesforce CI key) | Yearly | RB-09 variant | None |
| RDS master password | Managed by RDS (Secrets Manager integration not used; set once, stored offline by the owner) | — | — |

## 7. Data protection

| Concern | Control |
|---|---|
| Encryption in transit | TLS to Salesforce (REST, gRPC), SQS, SSM, CloudWatch; TLS to RDS (`sslmode=verify-full` with the RDS CA bundle); Caddy/ALB TLS for ops-api; hub ↔ mock ERP over the private Docker/VPC network (plain HTTP inside the host/VPC is an accepted risk for the simulator, THR-22) |
| Encryption at rest | RDS storage encryption (AWS-managed KMS key); SQS SSE-SQS; EBS encryption; CloudWatch Logs default encryption; SSM SecureString with `aws/ssm` |
| Masking in logs | Log-event processor masks configured JSON paths and patterns (street lines, postal codes, emails, phone numbers, JWTs, `Authorization` headers); payloads logged only at DEBUG, which is disabled in AWS |
| Masking in APIs | `PiiMaskingPolicy` for `SB_VIEWER` ([11 §2.6](11-API-SPECIFICATION.md)) |
| Minimisation | Only fields in the mappings ([12 §2.4](12-INTEGRATION-DESIGN.md)) are read or stored; no contacts, emails or phone numbers are synced |
| Retention | [10 §8](10-DATABASE-DESIGN.md#8-data-retention-strategy) |
| Erasure requests | Not supported in v1 (synthetic data); future work in [21](21-RISK-REGISTER-AND-FUTURE-ROADMAP.md) |

## 8. Application security controls (OWASP API Security Top 10 2023)

| Risk | Control in SyncBridge |
|---|---|
| API1 Broken object level authorisation | Single tenant; all objects visible to any authenticated role; mutations restricted by role |
| API2 Broken authentication | §3; no API keys or passwords for users |
| API3 Broken object property level authorisation | Explicit response DTOs; masking for viewers; request DTOs accept only listed fields (unknown fields rejected) |
| API4 Unrestricted resource consumption | Rate limits, `limit ≤ 100`, body ≤ 64 KB, statement timeouts, trace ≤ 500 entries |
| API5 Broken function level authorisation | Route table per endpoint + deny-all default; tests per role and endpoint (TS-016) |
| API6 Unrestricted access to sensitive business flows | Reasons and audit on every mutation; admin-only discard and policy changes |
| API7 Server-side request forgery | The ops-api never fetches user-supplied URLs; Salesforce and ERP base URLs come from configuration only |
| API8 Security misconfiguration | Caddy allow-list of paths; actuator locked down; startup checks for unsafe profiles; ZAP baseline |
| API9 Improper inventory management | Inventory in [11 §3](11-API-SPECIFICATION.md); OpenAPI contract test; only `/api/v1` |
| API10 Unsafe consumption of APIs | Salesforce/ERP/SQS inputs validated by the pipeline; size limits; schema versions; no deserialisation into arbitrary types (Jackson default typing disabled) |

Other: all SQL parameterised (`JdbcClient` named parameters); no dynamic SQL from input; JSON logs escape values; dependency versions managed by the Boot BOM.

## 9. Supply chain and build security
- Dependencies: Boot BOM, OWASP Dependency-Check in CI (fail on CVSS ≥ 7 unless suppressed with a dated justification), Dependabot for Maven, npm (LWC Jest) and GitHub Actions.
- Images: runtime `eclipse-temurin:21-jre-noble`, Docker's official image pulled through AWS's mirror `public.ecr.aws/docker/library` (the arm64 digest matched Docker Hub's on 17 Dec 2026), with Ubuntu's security updates applied at build time; non-root; Trivy scan fails the build on HIGH/CRITICAL fixable vulnerabilities; images tagged by commit SHA; ECR scan on push.
- CI: actions pinned by SHA; OIDC trust limited to repository and environment; deploys need the owner's approval (ADR-0020).

## 10. Security logging and monitoring
| Event | Where | Alert |
|---|---|---|
| 401/403 on ops-api | Logs (INFO, no token content) + metric `syncbridge.api.auth.failures` | > 20 in 5 min |
| Every ops mutation | `audit_event` | — |
| Integration user logins | Salesforce Login History | Manual review per slice |
| Salesforce Setup changes | Setup Audit Trail | Manual review |
| IAM / SSM access | CloudTrail (management events, default) | — |
| Certificate expiry | Daily check of SSM certificates' `notAfter` → metric | < 30 days |
| Unsafe profile in AWS | Startup failure | Deployment fails |

## 11. STRIDE threat model

Likelihood (L) and impact (I): H/M/L. Severity: H if both ≥ M and one is H; M if either is M; L otherwise.

| ID | STRIDE | Threat | Attack surface | I | L | Sev | Mitigation | Detection | Residual |
|---|---|---|---|---|---|---|---|---|---|
| THR-01 | Spoofing | Forged JWT to ops-api | Public `/api/v1` | H | L | M | RS256 only, certificate pinning to org cert, `iss`/`aud` checks | 401 metric | L |
| THR-02 | Spoofing | Captured token replayed within 2 min | TLS-terminated traffic | M | L | L | TLS everywhere, 2-min expiry, idempotency keys limit repeated mutations | Audit anomalies | L (no `jti`) |
| THR-03 | Spoofing / repudiation | Other Apex code in the org calls the Named Credential with forged actor headers | Salesforce org code | M | L | L | Principals granted only via SyncBridge permission sets; actor labelled "asserted"; org code review | Audit review | M (accepted, ADR-0010) |
| THR-04 | Spoofing | Hub private key stolen → act as integration user | SSM, instance | H | L | M | SSM SecureString, path-scoped IAM, IMDSv2 hop limit 1, login IP restriction, rotation RB-09 | Login History from unknown IP | L |
| THR-05 | Spoofing / tampering | Fake ERP events injected into QUE-03 | AWS IAM | H | L | M | Queue policies allow `SendMessage` only from the mock ERP's role; hub validates schema and versions | CloudTrail data events (optional) | L |
| THR-06 | Tampering | SQS messages altered | AWS | M | L | L | IAM, TLS, SSE-SQS | — | L |
| THR-07 | Tampering | Direct DB changes bypass invariants | RDS | H | L | M | Private subnets, SG, role grants, no shared superuser use, column-level grants | Audit gaps in reconciliation | L |
| THR-08 | Tampering | Malicious field values (SQL/log injection) from Salesforce or ERP | Inbound payloads | M | M | M | Parameterised SQL, JSON log encoding, validation chain, size limits | Quarantine metrics | L |
| THR-09 | Repudiation | Operator denies a discard or policy change | ops-api | M | L | L | Append-only audit with role, actor, reason, before/after | — | L |
| THR-10 | Information disclosure | PII in logs | CloudWatch | M | M | M | Masking processor, DEBUG off in AWS, log-scan test with seeded PII | Test fails build | L |
| THR-11 | Information disclosure | Viewer sees addresses | ops-api | M | M | M | Masking policy, role tests | — | L |
| THR-12 | Information disclosure | Secrets in Git, Terraform state or CI logs | Repo, S3 state, Actions | H | M | H | SSM placeholders + `ignore_changes`, `.gitignore`, secret scanning (GitHub push protection), CI masks | Push protection | L |
| THR-13 | Information disclosure | Actuator or stack traces exposed | Edge | M | M | M | Path allow-list, `show-details: never`, generic 500 problem bodies | ZAP baseline | L |
| THR-14 | Denial of service | Flood of ops-api requests | Public endpoint | M | M | M | Rate limits per principal (after auth), Caddy request limits, small payload limit | 429/5xx metrics | M (no WAF in Topology A; WAF on ALB in B) |
| THR-15 | Denial of service | Hub bug burns the org's API allocation | Salesforce API | H | M | H | Governor share, floors, limit pause, alarm at 80% of share | Governor metrics | L |
| THR-16 | Denial of service | Poison message blocks a FIFO group | SQS | M | M | M | Fast DLQ for permanent errors, receive limit, alarms | DLQ alarm | L |
| THR-17 | Denial of service | Event flood exhausts the 10,000/day delivery allocation | Pub/Sub | M | L | L | Channel allow-list, alarm on delivery rate, reconciliation as fallback | Delivery metric | M (org-level limit) |
| THR-18 | Elevation of privilege | Viewer invokes operator/admin endpoints | ops-api, Apex | H | L | M | Three-layer checks (§4), per-role tests | 403 metric | L |
| THR-19 | Elevation of privilege | Integration user over-privileged | Salesforce | H | M | H | Least-privilege permission set, review checklist, no Modify All Data | Slice 7 review | L |
| THR-20 | Elevation of privilege | CI role assumed from another branch/fork | GitHub OIDC | H | L | M | `sub` pinned to the owner and repository IDs (immutable subject) + environment; manual start only (required reviewers are not offered on GitHub Free for private repositories) | CloudTrail `AssumeRoleWithWebIdentity` | L |
| THR-21 | Elevation of privilege | RCE through a vulnerable dependency | JVM, containers | H | L | M | Dependency-Check, Trivy, non-root, read-only FS, patching cadence | Scans | L |
| THR-22 | Tampering / spoofing | Mock ERP admin or API reached by an attacker | Internal network | M | L | L | Not published; API key; SSM port forwarding only | — | L (plain HTTP inside host accepted) |
| THR-23 | Spoofing | Domain/DNS hijack redirects Named Credential callouts | DNS registrar | H | L | M | Registrar MFA, CAA record for Let's Encrypt, certificate monitoring | Cert transparency alerts (optional) | L |
| THR-24 | Information disclosure | Error responses leak internals | ops-api | L | M | L | Stable problem codes, generic 500 detail, correlation ID only | ZAP | L |

## 12. Security testing (summary; details in [17](17-TESTING-STRATEGY.md))
Role × endpoint authorisation matrix tests; JWT negative tests (wrong `alg`, `aud`, `iss`, expired, future `nbf`, tampered payload); masking tests per role; log-scan test for seeded PII and secrets; Dependency-Check, Trivy and ZAP baseline in CI/S7; Apex tests for custom-permission checks; integration user permission-set review; IAM Access Analyzer on Terraform output.

## 13. Accepted risks
| ID | Risk accepted for the demo | Why | Revisit when |
|---|---|---|---|
| SEC-A1 | No WAF in Topology A | Cost; small public surface with JWT | Topology B (AWS WAF on ALB) |
| SEC-A2 | Actor identity asserted by Apex, not signed (THR-03) | Platform limitation of named principals | If per-user principals with formulas are verified (T-6.1) |
| SEC-A3 | Plain HTTP between hub and mock ERP inside the host/VPC | Simulator; private network | Real ERP integration |
| SEC-A4 | Single-AZ, single instance | Cost (NFR-10) | Topology B |
