# Topology A (docs/19 §2): network, ECR, SQS, SSM names, RDS, instance role, the Compose host, and (T-7.1) log groups,
# alarms ALR-xx, the SyncBridge-Overview dashboard, the alert topic and the cost budget. Applied only through
# deploy.yml or by hand after a review of the plan. The GitHub OIDC deploy role lives in ../../bootstrap.

locals {
  name = "syncbridge-${var.environment}"
  path = "/syncbridge/${var.environment}"
}

module "network" {
  source = "../../modules/network"
  name   = local.name
  cidr   = var.vpc_cidr
}

module "ecr" {
  source = "../../modules/ecr"
}

module "sqs" {
  source = "../../modules/sqs"
}

module "ssm" {
  source = "../../modules/ssm"
  path   = local.path
}


module "rds" {
  source              = "../../modules/rds"
  name                = local.name
  private_subnet_ids  = module.network.private_subnet_ids
  security_group_id   = module.network.rds_security_group_id
  instance_class      = var.db_instance_class
  skip_final_snapshot = var.db_skip_final_snapshot

  backup_retention_days = var.db_backup_retention_days
}

module "iam" {
  source              = "../../modules/iam"
  name                = local.name
  parameter_path      = local.path
  queue_arns          = module.sqs.queue_arns
  log_group_arns      = module.observability.log_group_arns
  ecr_repository_arns = module.ecr.repository_arns
}

module "compute" {
  source                = "../../modules/compute-ec2"
  name                  = local.name
  instance_type         = var.instance_type
  subnet_id             = module.network.public_subnet_ids[0]
  security_group_id     = module.network.edge_security_group_id
  instance_profile_name = module.iam.instance_profile_name
}

module "observability" {
  source                 = "../../modules/observability"
  path                   = local.path
  environment            = var.environment
  region                 = var.region
  alert_email            = var.alert_email
  dlq_names              = module.sqs.dlq_names
  commands_queue_name    = module.sqs.commands_queue_name
  db_instance_identifier = module.rds.identifier
  instance_id            = module.compute.instance_id
}

module "budget" {
  source           = "../../modules/budget"
  environment      = var.environment
  alerts_topic_arn = module.observability.alerts_topic_arn
}
