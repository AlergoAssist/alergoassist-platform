variable "authorized_account_id" {
  description = "AWS account authorized for PROD web hosting."
  type        = string

  validation {
    condition     = can(regex("^[0-9]{12}$", var.authorized_account_id))
    error_message = "authorized_account_id must be a twelve-digit AWS account ID."
  }
}

variable "allow_http_website" {
  description = "Academic-only exception to enable the existing S3 Website HTTP endpoint; keep false for clinical production."
  type        = bool
  default     = false
}

variable "active_release" {
  description = "Optional immutable application release identifier published with the web deployment."
  type        = string
  default     = null
  nullable    = true

  validation {
    condition     = var.active_release == null || can(regex("^[a-f0-9]{40}$", var.active_release))
    error_message = "active_release must be null or a full lowercase Git SHA."
  }
}
