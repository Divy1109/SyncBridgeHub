variable "region" {
  description = "AWS region (ADR-0013 default)."
  type        = string
  default     = "ap-south-1"
}

variable "environment" {
  type    = string
  default = "demo"
}

variable "vpc_cidr" {
  type    = string
  default = "10.20.0.0/16"
}

variable "instance_type" {
  type    = string
  default = "t4g.small"
}

variable "db_instance_class" {
  type    = string
  default = "db.t4g.micro"
}

variable "db_backup_retention_days" {
  description = "1 while the account is on the AWS free plan, which refuses 7 (FreeTierRestrictionError, first deploy 16 Dec 2026); set 7 on a paid plan."
  type        = number
  default     = 1
}

variable "db_skip_final_snapshot" {
  type    = bool
  default = true
}

variable "alert_email" {
  description = "Alert recipient (docs/16 §6). Put it in a git-ignored terraform.tfvars; empty means no subscription."
  type        = string
  default     = ""
  sensitive   = true
}
