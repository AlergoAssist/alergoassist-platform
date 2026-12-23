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

variable "release_bucket_name" {
  description = "QA release bucket used for the versioned Cloudflare CA bundle."
  type        = string

  validation {
    condition     = can(regex("^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$", var.release_bucket_name))
    error_message = "release_bucket_name must be a valid S3 bucket name."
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

variable "enable_cloudfront" {
  description = "Explicitly enable the existing CloudFront edge after the web migration is approved."
  type        = bool
  default     = false
}

module "web" {
  source            = "../../modules/web-hosting"
  environment       = "qa"
  account_id        = var.authorized_account_id
  active_release    = var.active_release
  enable_cloudfront = var.enable_cloudfront
  site = var.site == null ? null : {
    domain_name     = var.site.domain_name
    api_domain_name = var.site.api_domain_name
    certificate_arn = var.site.certificate_arn
    trust_store = {
      bucket  = var.release_bucket_name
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
