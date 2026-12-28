variable "environment" {
  type = string
}

variable "alerts_topic_arn" {
  type = string
}

variable "monthly_limit_usd" {
  type    = number
  default = 30
}

variable "forecast_alerts_usd" {
  description = "ALR-19 thresholds (P3)."
  type        = list(number)
  default     = [20, 30]
}
