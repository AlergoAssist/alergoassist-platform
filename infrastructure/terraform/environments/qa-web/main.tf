terraform {
  required_version = ">= 1.10, < 2.0"

  backend "s3" {
    bucket              = "alergoassist-tfstate-533267218013"
    key                 = "alergoassist/qa/web/terraform.tfstate"
    region              = "us-east-1"
    allowed_account_ids = ["533267218013"]
    encrypt             = true
    use_lockfile        = true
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
  allowed_account_ids = ["533267218013"]

  default_tags {
    tags = {
      Project     = "AlergoAssist"
      Environment = "qa"
      ManagedBy   = "Terraform"
    }
  }
}

variable "site" {
  description = "QA Web and API hostnames, Web certificate, and dedicated versioned Cloudflare CA."
  type = object({
    domain_name        = string
    api_domain_name    = string
    certificate_arn    = string
    truststore_version = string
  })
  default = null
}

variable "active_release" {
  description = "Full Git SHA of the verified Web build already present in S3."
  type        = string
  default     = null
}

module "web" {
  source         = "../../modules/web-hosting"
  environment    = "qa"
  account_id     = "533267218013"
  active_release = var.active_release
  site = var.site == null ? null : {
    domain_name     = var.site.domain_name
    api_domain_name = var.site.api_domain_name
    certificate_arn = var.site.certificate_arn
    trust_store = {
      bucket  = "alergoassist-qa-releases-533267218013"
      key     = "web-ingress/cloudflare-ca.pem"
      version = var.site.truststore_version
    }
  }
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

output "active_release" {
  value = module.web.active_release
}
