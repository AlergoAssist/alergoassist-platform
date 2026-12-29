variable "environment" {
  description = "Environment segment used in the SSM parameter path."
  type        = string
}

variable "parameters" {
  description = "Non-sensitive deployment references grouped by their stable contract key."
  type = map(object({
    value   = string
    enabled = bool
  }))
}
