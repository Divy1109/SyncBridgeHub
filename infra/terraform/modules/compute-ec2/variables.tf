variable "name" {
  type = string
}

variable "instance_type" {
  type    = string
  default = "t4g.small"
}

variable "subnet_id" {
  type = string
}

variable "security_group_id" {
  type = string
}

variable "instance_profile_name" {
  type = string
}

variable "compose_version" {
  description = "Docker Compose plugin release tag."
  type        = string
  default     = "v2.39.1"
}
