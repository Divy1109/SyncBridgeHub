# ADR-0017 · Secrets and configuration in SSM Parameter Store

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | NFR-11 · [14 §6](../14-SECURITY-ARCHITECTURE.md) · [19](../19-INFRASTRUCTURE-AND-DEPLOYMENT.md) |

## Context
The brief says "SSM Parameter Store — Secrets and config (cheaper than Secrets Manager)" and "secrets in SSM".

## Problem
Where do the hub's secrets (Salesforce private key, consumer key, database passwords, ops-api verification certificates) and environment configuration live, and how do processes read them without static credentials?

## Decision
1. Parameters under `/syncbridge/<env>/…` (env = `demo`; `local` never uses SSM):

   | Parameter | Type | Read by |
   |---|---|---|
   | `/syncbridge/demo/salesforce/consumer-key` | SecureString | hub |
   | `/syncbridge/demo/salesforce/private-key-pem` | SecureString | hub |
   | `/syncbridge/demo/salesforce/username` | String | hub |
   | `/syncbridge/demo/salesforce/login-url` | String | hub |
   | `/syncbridge/demo/salesforce/standard-pricebook-id` | String | hub (PricebookEntry inserts; added 17 Dec 2026, FC-41) |
   | `/syncbridge/demo/opsapi/sf-signing-cert-pem` (and `-next`) | String (public) | hub |
   | `/syncbridge/demo/opsapi/expected-issuer` | String | hub |
   | `/syncbridge/demo/db/app-password` | SecureString | hub |
   | `/syncbridge/demo/db/migrator-password` | SecureString | migration step |
   | `/syncbridge/demo/db/retention-password` | SecureString | hub (reconciler role) |
   | `/syncbridge/demo/erp/db-password` | SecureString | mock-erp |
   | `/syncbridge/demo/erp/api-key` | SecureString | hub (sends) and mock-erp (checks) |
2. SecureString parameters use the AWS-managed key `aws/ssm`; standard tier (free, ≤ 4 KB per value; a PEM key fits).
3. Applications load them at startup with Spring Cloud AWS (`spring.config.import=optional:aws-parameterstore:/syncbridge/demo/`), using the instance profile (Topology A) or task role (Topology B). IAM allows `ssm:GetParametersByPath` on `/syncbridge/demo/*` and `kms:Decrypt` via SSM only.
4. Terraform creates parameter *names* with placeholder values and `lifecycle { ignore_changes = [value] }`; real values are put once by the owner with the AWS CLI, so secrets never enter Terraform state or Git.
5. Rotation is manual with runbooks (RB-09, RB-10, RB-11); the hub reads secrets at startup, so rotation = put new value + restart (certificates allow overlap).

## Alternatives considered
| Option | Why not chosen |
|---|---|
| AWS Secrets Manager | US$0.40 per secret per month and per-call cost; automatic rotation not needed for these secrets; brief prefers SSM |
| Environment variables in Compose / task definitions | Secrets visible in instance metadata, `docker inspect` and Terraform state |
| Secrets in Terraform variables | End up in state files |
| HashiCorp Vault | Another server to run |

## Advantages
- No secret in Git, images, Terraform state or CI logs.
- No static AWS keys: access is through roles.
- Free at this scale.

## Disadvantages
- No automatic rotation; restart needed to pick up changes.
- Parameter values must be seeded manually after the first `terraform apply`.

## Consequences
- Startup fails fast with a clear message if a required parameter is missing.
- The local profile reads the same keys from a git-ignored `.env` file (documented, never committed).

## Risks
| Risk | Mitigation |
|---|---|
| Over-broad IAM read (e.g. `/*`) | Path-scoped policy; IAM Access Analyzer check in Slice 7 |
| Secret printed in logs at startup | Spring Boot property sanitising; log scan test for seeded secrets |

## Technical justification
Matches the brief, costs nothing, and keeps the "no static keys" rule with role-based access.
