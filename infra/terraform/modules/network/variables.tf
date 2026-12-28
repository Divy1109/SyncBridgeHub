variable "name" {
  description = "Name prefix, e.g. syncbridge-demo."
  type        = string
}

variable "cidr" {
  description = "VPC CIDR (docs/19 §2)."
  type        = string
  default     = "10.20.0.0/16"
}
