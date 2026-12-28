variable "path" {
  description = "Log group prefix, e.g. /syncbridge/demo."
  type        = string
}

variable "environment" {
  description = "Environment name; also the value of every hub metric's environment dimension."
  type        = string
}

variable "region" {
  type = string
}

variable "services" {
  type    = list(string)
  default = ["hub", "mock-erp", "caddy", "console"]
}

variable "alert_email" {
  description = "Where alerts go (docs/16 §6). Set it in a git-ignored terraform.tfvars; empty means no subscription."
  type        = string
  default     = ""
  sensitive   = true
}

variable "dlq_names" {
  description = "SQS dead-letter queue names (ALR-02)."
  type        = list(string)
}

variable "commands_queue_name" {
  description = "The ERP commands queue name (ALR-03)."
  type        = string
}

variable "db_instance_identifier" {
  type = string
}

variable "instance_id" {
  type = string
}
