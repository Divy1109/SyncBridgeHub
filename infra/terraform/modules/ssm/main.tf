# Parameter names of ADR-0017 with placeholder values. The owner puts the real values with the AWS CLI; OpenTofu ignores
# later value changes, so no secret ever enters state or Git.

locals {
  parameters = {
    "salesforce/consumer-key"          = "SecureString"
    "salesforce/private-key-pem"       = "SecureString"
    "salesforce/username"              = "String"
    "salesforce/login-url"             = "String"
    "salesforce/standard-pricebook-id" = "String"
    "opsapi/sf-signing-cert-pem"       = "String"
    "opsapi/sf-signing-cert-pem-next"  = "String"
    "opsapi/expected-issuer"           = "String"
    "db/app-password"                  = "SecureString"
    "db/migrator-password"             = "SecureString"
    "db/retention-password"            = "SecureString"
    "erp/db-password"                  = "SecureString"
    "erp/api-key"                      = "SecureString"
    # Console beside the hub (C09 §2, ADR-0022). The hub reads only the public key; the deploy writes the rest
    # into the console's private env file. Until the client ID is set, the deploy leaves the console stopped.
    "opsapi/console-public-key-pem" = "String"
    "console/client-id"             = "SecureString"
    "console/client-secret"         = "SecureString"
    "console/signing-key-pem"       = "SecureString"
    "console/presenter-username"    = "String"
    "console/instance-url"          = "String"
    "console/org-id"                = "String"
    "console/account-ids"           = "String" # approved Northwind accounts, comma-separated (writes need a list)
  }
}

resource "aws_ssm_parameter" "this" {
  for_each = local.parameters
  name     = "${var.path}/${each.key}"
  type     = each.value
  tier     = "Standard"
  # The hub treats this exact value as "not set" where a missing value is allowed (OpsApiProperties.SSM_PLACEHOLDER).
  value = "placeholder-set-with-aws-cli"

  lifecycle {
    ignore_changes = [value]
  }
}
