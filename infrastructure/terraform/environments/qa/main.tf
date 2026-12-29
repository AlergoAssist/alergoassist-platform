terraform {
  required_version = ">= 1.10, < 2.0"

  backend "s3" {
    region       = "us-east-1"
    encrypt      = true
    use_lockfile = true
  }

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }
}

provider "aws" {
  region              = "us-east-1"
  allowed_account_ids = [var.authorized_account_id]

  default_tags {
    tags = {
      Project     = "AlergoAssist"
      Environment = "qa"
      ManagedBy   = "Terraform"
    }
  }
}

module "platform" {
  source                = "../../modules/platform"
  environment           = "qa"
  authorized_account_id = var.authorized_account_id
  deployment            = var.deployment
}

module "environment" {
  source                 = "../../modules/environment"
  name                   = "qa"
  account_id             = module.platform.authorized_account_id
  cidr                   = "10.10.0.0/16"
  deployment             = module.platform.deployment
  qa_pages_origin_secret = var.qa_pages_origin_secret
}

output "platform_contract" {
  description = "Validated non-secret environment contract metadata."
  value = {
    environment           = module.platform.environment
    authorized_account_id = module.platform.authorized_account_id
    qa_mode               = module.platform.deployment.qa_mode
  }
}

output "handoff" {
  description = "Non-secret network, database and workload metadata."
  value       = module.environment.handoff
}

output "api_gateway_endpoint" {
  description = "Generated AWS endpoint for the QA HTTP API. Invocation requires explicit QA Pages opt-in."
  value       = module.environment.api_gateway_endpoint
}

output "api_gateway_custom_domain" {
  description = "Regional API Gateway custom-domain target for approved external DNS configuration."
  value       = module.environment.api_gateway_custom_domain
}

output "parameter_names" {
  description = "Non-sensitive SSM parameter names for QA deployment tooling."
  value       = module.environment.parameter_names
}
