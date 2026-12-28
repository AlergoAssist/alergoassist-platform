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

module "web" {
  count          = var.allow_http_website ? 1 : 0
  source         = "../../modules/web-hosting"
  environment    = "prod"
  account_id     = var.authorized_account_id
  active_release = var.active_release
}

output "web_bucket" {
  value = try(module.web[0].web_bucket, null)
}

output "distribution_id" {
  value = try(module.web[0].distribution_id, null)
}

output "distribution_dns_name" {
  value = try(module.web[0].distribution_dns_name, null)
}

output "website_url" {
  value = try(module.web[0].website_url, null)
}

output "publication_contract" {
  description = "Non-secret contract for an explicitly enabled academic HTTP publication."
  value = {
    environment        = "prod"
    http_website       = var.allow_http_website
    active_release     = var.active_release
    requires_https     = true
    cloudfront_enabled = false
  }
}
