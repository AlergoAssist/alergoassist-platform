terraform {
  required_version = ">= 1.10, < 2.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = ">= 6.0, < 7.0"
    }
  }
}

resource "terraform_data" "contract" {
  input = {
    environment           = var.environment
    authorized_account_id = var.authorized_account_id
    qa_mode               = var.deployment.qa_mode
  }

  lifecycle {
    precondition {
      condition     = contains(["qa", "prod"], var.environment)
      error_message = "The platform contract only supports qa or prod environments."
    }

    precondition {
      condition     = can(regex("^[0-9]{12}$", var.authorized_account_id))
      error_message = "authorized_account_id must be a twelve-digit AWS account ID."
    }

    precondition {
      condition     = contains(["active", "inactive"], var.deployment.qa_mode)
      error_message = "qa_mode must be active or inactive."
    }

    precondition {
      condition     = var.environment == "qa" || var.deployment.qa_mode == "active"
      error_message = "qa_mode is only inactive for the QA cost-control profile."
    }
  }
}

output "environment" {
  value = var.environment
}

output "authorized_account_id" {
  value = var.authorized_account_id
}

output "deployment" {
  value = var.deployment
}
