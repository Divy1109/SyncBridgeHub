# ADR-0013 · AWS deployment: Topology A (one EC2 with Compose) deployed, Topology B (ECS Fargate) documented

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | NFR-04, NFR-10, NFR-15 · CMP-15 · [07 §11](../07-SYSTEM-ARCHITECTURE.md) · [19](../19-INFRASTRUCTURE-AND-DEPLOYMENT.md) · ADR-0001 |

## Context
The brief (§2.10) allows "ECS Fargate (hub + mock-erp) or one EC2 with Docker Compose if you want the cheapest demo", with RDS PostgreSQL micro single-AZ, SQS FIFO + DLQ, SNS email, CloudWatch alarms, SSM, ECR, GitHub Actions through OIDC, Terraform for everything, and "Multi-AZ RDS and autoscaling are described in an ADR, not deployed". The ops-api must be reachable over public HTTPS with a trusted certificate for Salesforce Named Credential callouts (ADR-0010).

## Problem
Which AWS topology gives a working, secure, reproducible demo at the lowest cost, while showing how the system would run in production?

## Decision
**Topology A — deployed for the demo.**
- VPC with two public and two private subnets (two AZs, required for the RDS subnet group); **no NAT gateway**.
- One EC2 `t4g.small` (Graviton, Amazon Linux 2023) in a public subnet with an Elastic IP; IMDSv2 required; no SSH (port 22 closed), administration through SSM Session Manager.
- Docker Compose on the instance: `caddy` (TLS with Let's Encrypt, ports 80/443), `hub` (profile `all`), `mock-erp`. Container logs go to CloudWatch Logs through the `awslogs` driver.
- RDS PostgreSQL 17 `db.t4g.micro`, single-AZ, private subnets, not publicly accessible, storage encrypted, 7-day automated backups; databases `syncbridge` and `erp`.
- SQS FIFO queues and DLQs (ADR-0003), SNS topic with email subscription, CloudWatch alarms and dashboard, SSM parameters, ECR repositories `syncbridge-hub` and `syncbridge-mock-erp`.
- Security groups: EC2 inbound 443 and 80 (ACME) only; RDS inbound 5432 from the EC2 security group only.
- Region default `ap-south-1` (assumption, configurable).

**Topology B — documented, not deployed.** ECS Fargate services per role group (`listener` 1 task, `workers` = consumer+relay+writer 1–n, `reconciler` 1, `ops-api` 1–n, `mock-erp` 1) in private subnets; ALB with ACM certificate; VPC endpoints for SQS, SSM, ECR, CloudWatch Logs and S3 instead of NAT; RDS Multi-AZ; read replica for the reconciler; autoscaling of `workers` on SQS `ApproximateNumberOfMessagesVisible` and oldest-message age.

**Cost estimate (Topology A, on-demand list prices, to verify with the AWS Pricing Calculator):** EC2 t4g.small ≈ US$12/month, RDS db.t4g.micro ≈ US$12, 20 GB gp3 ≈ US$2.5, public IPv4 ≈ US$3.7, CloudWatch custom metrics beyond the free 10 ≈ US$6 (≤ 30 exported metrics, ADR-0014), logs, SQS, SNS, SSM standard ≈ US$1 → **≈ US$35/month if running 24×7, ≈ US$1.2 per running day**. Free-plan credits, if the account has them, reduce this ([22](../22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md)).

## Alternatives considered
| Option | Why not chosen as the deployed topology |
|---|---|
| ECS Fargate + ALB (Topology B) | ALB ≈ US$16+/month and Fargate tasks for 5 services, plus NAT or endpoints, roughly triple the cost |
| EKS | Control plane cost alone exceeds the budget; no signal for this project |
| Lambda + API Gateway | Excluded by the brief; long-lived gRPC stream |
| EC2 in a private subnet behind NAT | NAT gateway ≈ US$32+/month |
| Lightsail | Not covered by the brief's Terraform/ECS story; fewer IAM integrations |

## Advantages
- Lowest cost that still uses every AWS service the brief lists.
- One `terraform apply` / `terraform destroy`; nothing left running between demo days except the state bucket.
- Topology B reuses the same image and profiles (ADR-0001), so the move is configuration.

## Disadvantages
- Single instance and single-AZ database: no high availability (accepted for the demo, NFR-10).
- The hub and mock ERP share a host; chaos on one can starve the other (container CPU/memory limits set).
- EC2 patching is the owner's job (AL2023 automatic security updates enabled).

## Consequences
- A domain name is required for Let's Encrypt and the Named Credential ([22](../22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md)).
- The deployment pipeline differs per topology: SSM Run Command (`docker compose pull && up -d`) for A, `ecs update-service` for B ([19](../19-INFRASTRUCTURE-AND-DEPLOYMENT.md)).

## Risks
| Risk | Mitigation |
|---|---|
| Public instance attacked | Only 443/80 open; Caddy in front; ops-api requires JWT; ZAP baseline; GuardDuty optional |
| Let's Encrypt rate limits during repeated rebuilds | Persist Caddy's certificate volume on EBS across `compose` restarts; use staging CA in tests |
| Cost overrun from forgotten stack | AWS Budget alarm at US$20 and US$30; destroy after each demo |

## Technical justification
The brief explicitly offers the EC2 option for the cheapest demo; documenting Topology B keeps the production story honest without paying for it, and matches "Multi-AZ RDS and autoscaling are described in an ADR, not deployed".
