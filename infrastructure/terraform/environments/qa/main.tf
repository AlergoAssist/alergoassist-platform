terraform {
  required_version = ">= 1.10, < 2.0"

  backend "s3" {
    region              = "us-east-1"
    allowed_account_ids = ["533267218013"]
    encrypt             = true
    use_lockfile        = true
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
  allowed_account_ids = ["533267218013"]

  default_tags {
    tags = {
      Project     = "AlergoAssist"
      Environment = "qa"
      ManagedBy   = "Terraform"
    }
  }
}

module "environment" {
  source                 = "../../modules/environment"
  name                   = "qa"
  account_id             = "533267218013"
  cidr                   = "10.10.0.0/16"
  deployment             = var.deployment
  qa_pages_origin_secret = var.qa_pages_origin_secret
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
