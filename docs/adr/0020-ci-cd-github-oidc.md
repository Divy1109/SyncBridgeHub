# ADR-0020 · CI/CD with GitHub Actions and OIDC federation to AWS

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | NFR-11, NFR-13 · CMP-16 · [19 §6](../19-INFRASTRUCTURE-AND-DEPLOYMENT.md) |

## Context
The brief lists "Docker, GitHub Actions (OIDC to AWS) — Build, test, deploy without static keys" and the demo's last step shows "Terraform apply/destroy and the CI pipeline".

## Problem
How are builds, tests, image publishing, infrastructure changes and deployments automated without storing long-lived AWS credentials, while keeping the owner's explicit approval before anything reaches AWS?

## Decision
1. Workflows (described, not written, in this design):
   - `ci.yml` — on pull request and push to `main`: Maven build, unit tests, integration tests (Testcontainers on `ubuntu-latest`), ArchUnit, Jest (LWC), OWASP Dependency-Check, Trivy image scan, `terraform fmt -check`/`validate`/`tflint`, docs link check. Required for merge.
   - `deploy.yml` — `workflow_dispatch` only, GitHub environment `demo` (*amended 16 Dec 2026:* GitHub Free does not offer required reviewers on a private repository, so the gate is the manual start itself: only the owner starts it): assume AWS role via OIDC, `terraform plan` → approval → `apply`, build and push images to ECR tagged with the commit SHA, deploy (Topology A: SSM Run Command `docker compose pull && docker compose up -d`; Topology B: ECS service update), run smoke checks.
   - `destroy.yml` — `workflow_dispatch`, same environment and approval, `terraform destroy`.
   - `salesforce.yml` — validate-only deploy of `force-app` and Apex tests against the Developer Edition org (manual trigger).
2. AWS IAM OIDC provider `token.actions.githubusercontent.com`; role `syncbridge-github-deploy` trusts only `repo:<owner>@<owner-id>/<repository>@<repository-id>:environment:demo` (*amended 16 Dec 2026:* the repository uses GitHub's immutable subjects, which carry the owner and repository IDs; the first deploy run failed on the name-only form) with `aud = sts.amazonaws.com`; permissions scoped to the project's resources and the state bucket.
3. Terraform state in an S3 bucket with versioning and native S3 locking (`use_lockfile`), created once by a bootstrap step outside the main stack.
4. The Salesforce CI identity uses a separate External Client App and certificate; its private key is a GitHub *environment* secret (the only stored secret; AWS has none).

## Alternatives considered
| Option | Why not chosen |
|---|---|
| IAM user access keys in GitHub secrets | Static keys; explicitly what the brief avoids |
| AWS CodePipeline/CodeBuild | More AWS cost and setup; GitHub Actions is in the brief |
| Automatic deploy on every merge | The owner approves every step that reaches AWS |
| Terraform Cloud | External service and account; S3 state is sufficient |

## Advantages
- No AWS keys anywhere; short-lived credentials per run.
- Every deployment is an approved, logged GitHub run tied to a commit SHA.

## Disadvantages
- GitHub-hosted runners have limited resources; the integration suite must stay within runner time limits.
- The Salesforce CI key is a stored secret (scoped to the environment and a dedicated identity).

## Consequences
- Branch protection on `main` requires `ci.yml` to pass ([18](../18-PROJECT-STRUCTURE-AND-STANDARDS.md)).
- Image tags equal commit SHAs; releases are tagged `v0.MINOR.PATCH`.

## Risks
| Risk | Mitigation |
|---|---|
| Over-permissive OIDC trust (any branch or repo) | `sub` condition pinned to repo and environment; IAM Access Analyzer |
| Supply-chain risk from third-party actions | Pin actions by commit SHA; Dependabot for actions |

## Technical justification
OIDC federation is the standard way to give CI short-lived AWS credentials, and manual, approved deployments match how the owner already works.
