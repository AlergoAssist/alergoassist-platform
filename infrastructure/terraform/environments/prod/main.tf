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
      Environment = "prod"
      ManagedBy   = "Terraform"
    }
  }
}

module "platform" {
  source                = "../../modules/platform"
  environment           = "prod"
  authorized_account_id = var.authorized_account_id
  deployment            = var.deployment
}

module "environment" {
  source             = "../../modules/environment"
  name               = "prod"
  account_id         = module.platform.authorized_account_id
  cidr               = "10.20.0.0/16"
  deployment         = module.platform.deployment
  runtime_account_id = module.platform.authorized_account_id
  bastion            = var.bastion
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
  description = "Generated AWS endpoint for the PROD HTTP API. Default invocation remains disabled."
  value       = module.environment.api_gateway_endpoint
}

output "parameter_names" {
  description = "Non-sensitive SSM parameter names for PROD deployment tooling."
  value       = module.environment.parameter_names
}

output "bastion" {
  description = "Non-sensitive PROD Bastion handoff. Null while Bastion is disabled."
  value       = module.environment.handoff.bastion
}
