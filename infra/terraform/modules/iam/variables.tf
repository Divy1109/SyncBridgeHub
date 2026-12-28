variable "name" {
  type = string
}

variable "parameter_path" {
  description = "SSM path the instance may read, e.g. /syncbridge/demo."
  type        = string
}

variable "queue_arns" {
  type = list(string)
}

variable "log_group_arns" {
  type = list(string)
}

variable "ecr_repository_arns" {
  type = list(string)
}
