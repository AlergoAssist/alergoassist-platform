terraform {
  required_version = ">= 1.10, < 2.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = ">= 6.74, < 7.0"
    }
  }
}

variable "environment" {
  type = string

  validation {
    condition     = contains(["qa", "prod"], var.environment)
    error_message = "Select the qa or prod Web environment."
  }
}

variable "account_id" {
  type = string

  validation {
    condition     = can(regex("^[0-9]{12}$", var.account_id))
    error_message = "Use the AWS account ID for the selected environment."
  }
}

variable "active_release" {
  description = "Optional release identifier retained for publication metadata."
  type        = string
  default     = null

  validation {
    condition     = var.active_release == null || can(regex("^[a-f0-9]{40}$", var.active_release))
    error_message = "An active Web release must be a lowercase 40-character Git SHA."
  }
}
