# AWS demo stack destroyed · 21 Dec 2026

The AWS stack was destroyed at the end of the project. Runbook: [RB-15](../16-OBSERVABILITY-AND-OPERATIONS.md#rb-15--demo-reset-teardown-and-cost-check). Times are UTC.

| Time | Step | Result |
|---|---|---|
| 06:01 | `console-aws` squash-merged into `main` as `37ffc10` and pushed; CI run 50739605676 on `37ffc10` | ✓ all 6 jobs green |
| 06:01 | `destroy.yml` run 50739684747 on `main` (`37ffc10`), `confirm=destroy-demo` | started |
| 06:09 | Step "Destroy envs/demo": `Destroy complete! Resources: 99 destroyed.` RDS had `skip_final_snapshot = true`, so no snapshot was kept and the demo data is gone | ✓ |
| 06:12 | Step "Verify that nothing of envs/demo is left": after 6 tries 30 s apart, the tagging API still listed instance `i-…62f0`, volume `vol-…3736` and four security-group rules | ✗ run marked failed |
| ≈06:20 | Direct checks with the AWS CLI: the instance is `terminated` ("User initiated (2026-12-21 06:02:39 GMT)"); the volume and all four rules answer `NotFound` | ✓ nothing left |
| ≈06:20 | No RDS instance, no running or stopped EC2 instance, no SQS queue, no Elastic IP, no SSM parameter, no ECR repository, no `/syncbridge` log group, no SNS topic, no secret | ✓ |
| ≈06:20 | Left, as RB-15 expects: the bootstrap stack, which is free: state bucket `syncbridge-tfstate-…`, the GitHub OIDC provider, role `syncbridge-github-deploy` | ✓ |

**Why the run failed.** The tagging API keeps listing a terminated instance and its deleted parts for some time; the verify step waits only 3 minutes. The stack itself is gone. Finding, not fixed: the verify step could ask EC2 for the instance state instead of trusting the tag listing alone.

**After the teardown.** The Salesforce org still holds the Named Credential pointing at the old hub address, so the Sync Monitor's calls to the hub will fail until the stack is built again (not checked in the org). `deploy.yml` builds it again from the bootstrap stack; the hub database then starts empty.
