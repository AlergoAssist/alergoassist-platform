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
      version = "~> 6.74.0"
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

variable "authorized_account_id" {
  description = "AWS account authorized for QA web hosting. Supply explicitly for the replacement QA account."
  type        = string

  validation {
    condition     = can(regex("^[0-9]{12}$", var.authorized_account_id))
    error_message = "authorized_account_id must be a twelve-digit AWS account ID."
  }
}

module "web" {
  source      = "../../modules/web-hosting"
  environment = "qa"
  account_id  = var.authorized_account_id
}

output "web_bucket" {
  value = module.web.web_bucket
}

output "distribution_id" {
  value = module.web.distribution_id
}

output "distribution_dns_name" {
  value = module.web.distribution_dns_name
}

output "website_url" {
  value = module.web.website_url
}
