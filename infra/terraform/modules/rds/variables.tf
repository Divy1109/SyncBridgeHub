variable "name" {
  type = string
}

variable "private_subnet_ids" {
  type = list(string)
}

variable "security_group_id" {
  type = string
}

variable "engine_version" {
  description = "Major version only, so RDS applies minor upgrades."
  type        = string
  default     = "17"
}

variable "instance_class" {
  type    = string
  default = "db.t4g.micro"
}

variable "backup_retention_days" {
  description = "Automated backups and point-in-time restore window (ADR-0005: 7 days; an AWS free-plan account allows less)."
  type        = number
  default     = 7
}

variable "skip_final_snapshot" {
  description = "Demo default: the database is destroyed on purpose (docs/19 §10); set false to keep a snapshot."
  type        = bool
  default     = true
}
