# GitHub OIDC federation (ADR-0020, T-7.2): no AWS keys in GitHub. Kept in the bootstrap stack so destroy.yml cannot
# delete the role it runs as and the first deploy.yml run finds it. Trusts only jobs of the GitHub environment
# "demo" in this repository.

variable "github_subject_prefix" {
  description = <<-EOT
    The "sub" claim prefix GitHub issues for this repository. It uses immutable subjects
    (GET repos/{owner}/{repo}/actions/oidc/customization/sub → sub_claim_prefix): owner and repository carry their
    numeric IDs, so a renamed or re-created repository of the same name cannot deploy. Found by the first deploy run.
  EOT
  type        = string
}

variable "environment" {
  type    = string
  default = "demo"
}

data "aws_region" "current" {}

resource "aws_iam_openid_connect_provider" "github" {
  url            = "https://token.actions.githubusercontent.com"
  client_id_list = ["sts.amazonaws.com"]
}

data "aws_iam_policy_document" "deploy_trust" {
  statement {
    actions = ["sts:AssumeRoleWithWebIdentity"]
    principals {
      type        = "Federated"
      identifiers = [aws_iam_openid_connect_provider.github.arn]
    }
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:aud"
      values   = ["sts.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:sub"
      values   = ["${var.github_subject_prefix}:environment:${var.environment}"]
    }
  }
}

resource "aws_iam_role" "deploy" {
  name                 = "syncbridge-github-deploy"
  assume_role_policy   = data.aws_iam_policy_document.deploy_trust.json
  max_session_duration = 3600
}

locals {
  account = data.aws_caller_identity.current.account_id
  region  = data.aws_region.current.region
  arn     = "${local.region}:${local.account}"
}

# What deploy.yml and destroy.yml need for envs/demo: state, the stack's resources by name, image push and the
# SSM rollout. VPC and EC2 creation cannot be scoped to names, so EC2 is limited to the region instead; describe and
# token calls have no resource form.
#trivy:ignore:AVD-AWS-0057
data "aws_iam_policy_document" "deploy" {
  statement {
    sid       = "StateBucket"
    actions   = ["s3:ListBucket"]
    resources = [aws_s3_bucket.state.arn]
  }
  statement {
    sid       = "StateObjects"
    actions   = ["s3:GetObject", "s3:PutObject", "s3:DeleteObject"]
    resources = ["${aws_s3_bucket.state.arn}/${var.environment}/*"]
  }
  statement {
    sid       = "NetworkAndHostInRegion"
    actions   = ["ec2:*"]
    resources = ["*"]
    condition {
      test     = "StringEquals"
      variable = "aws:RequestedRegion"
      values   = [local.region]
    }
  }
  statement {
    sid     = "StackResourcesByName"
    actions = ["sqs:*", "ecr:*", "rds:*", "logs:*", "cloudwatch:*", "sns:*", "ssm:*"]
    resources = [
      "arn:aws:sqs:${local.arn}:syncbridge-*",
      "arn:aws:ecr:${local.arn}:repository/syncbridge-*",
      "arn:aws:rds:${local.arn}:db:syncbridge-*",
      "arn:aws:rds:${local.arn}:subgrp:syncbridge-*",
      "arn:aws:rds:${local.arn}:pg:syncbridge-*",
      "arn:aws:rds:${local.arn}:snapshot:syncbridge-*",
      "arn:aws:logs:${local.arn}:log-group:/syncbridge/*",
      "arn:aws:cloudwatch:${local.arn}:alarm:syncbridge-*",
      "arn:aws:cloudwatch::${local.account}:dashboard/SyncBridge-*",
      "arn:aws:sns:${local.arn}:syncbridge-*",
      "arn:aws:ssm:${local.arn}:parameter/syncbridge/*",
    ]
  }
  statement {
    sid = "DescribeAndTokens"
    actions = ["ecr:GetAuthorizationToken", "rds:Describe*", "rds:ListTagsForResource", "logs:Describe*",
      "cloudwatch:Describe*", "cloudwatch:GetDashboard", "cloudwatch:ListTagsForResource", "sns:ListTopics",
      "sqs:ListQueues", "ssm:DescribeParameters", "ssm:GetCommandInvocation", "ssm:ListCommandInvocations",
    "iam:GetOpenIDConnectProvider", "budgets:Describe*", "tag:GetResources"]
    resources = ["*"]
  }
  statement {
    sid       = "PublicAmiParameter"
    actions   = ["ssm:GetParameter", "ssm:GetParameters"]
    resources = ["arn:aws:ssm:${local.region}::parameter/aws/service/*"]
  }
  # SendCommand is authorised on the document and on the instance separately. The AWS-owned document has no tags, so
  # the tag condition applies to the instance only (first rollout, 16 Dec 2026: one statement for both was denied).
  statement {
    sid       = "RolloutDocument"
    actions   = ["ssm:SendCommand"]
    resources = ["arn:aws:ssm:${local.region}::document/AWS-RunShellScript"]
  }
  statement {
    sid       = "RolloutOnTheHost"
    actions   = ["ssm:SendCommand"]
    resources = ["arn:aws:ec2:${local.arn}:instance/*"]
    condition {
      test     = "StringEquals"
      variable = "ssm:resourceTag/Project"
      values   = ["syncbridge"]
    }
  }
  statement {
    sid     = "InstanceRoleOnly"
    actions = ["iam:*"]
    resources = ["arn:aws:iam::${local.account}:role/syncbridge-${var.environment}-*",
    "arn:aws:iam::${local.account}:instance-profile/syncbridge-${var.environment}-*"]
  }
  statement {
    sid       = "PassInstanceRoleToEc2"
    actions   = ["iam:PassRole"]
    resources = ["arn:aws:iam::${local.account}:role/syncbridge-${var.environment}-instance"]
    condition {
      test     = "StringEquals"
      variable = "iam:PassedToService"
      values   = ["ec2.amazonaws.com"]
    }
  }
  statement {
    sid       = "RdsServiceLinkedRole"
    actions   = ["iam:CreateServiceLinkedRole"]
    resources = ["*"]
    condition {
      test     = "StringEquals"
      variable = "iam:AWSServiceName"
      values   = ["rds.amazonaws.com"]
    }
  }
  statement {
    sid       = "RdsDefaultKey"
    actions   = ["kms:DescribeKey", "kms:CreateGrant"]
    resources = ["*"]
    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = ["rds.${local.region}.amazonaws.com"]
    }
  }
  statement {
    sid       = "RdsManagedMasterSecret"
    actions   = ["secretsmanager:DescribeSecret", "secretsmanager:CreateSecret", "secretsmanager:TagResource"]
    resources = ["arn:aws:secretsmanager:${local.arn}:secret:rds!*"]
  }
  statement {
    sid       = "Budget"
    actions   = ["budgets:ViewBudget", "budgets:ModifyBudget", "budgets:ListTagsForResource", "budgets:TagResource"]
    resources = ["arn:aws:budgets::${local.account}:budget/syncbridge-*"]
  }
}

resource "aws_iam_role_policy" "deploy" {
  name   = "syncbridge-github-deploy"
  role   = aws_iam_role.deploy.id
  policy = data.aws_iam_policy_document.deploy.json
}

output "deploy_role_arn" {
  description = "Set as the GitHub environment variable AWS_DEPLOY_ROLE_ARN of environment demo (no secret)."
  value       = aws_iam_role.deploy.arn
}
