variable "prefix" {
  description = "Queue name prefix; the application defaults expect syncbridge (docs/19 §4.2)."
  type        = string
  default     = "syncbridge"
}
