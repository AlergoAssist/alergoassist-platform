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

variable "site" {
  description = "Approved same-site hostnames, ACM viewer certificate and versioned CA for Cloudflare Web origin pulls."
  type = object({
    domain_name     = string
    api_domain_name = string
    certificate_arn = string
    trust_store = object({
      bucket  = string
      key     = string
      version = string
    })
  })
  default = null

  validation {
    condition = var.site == null ? true : (
      alltrue([for hostname in [var.site.domain_name, var.site.api_domain_name] :
        can(regex("^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.){2,}[a-z]{2,63}$", hostname))
      ]) &&
      var.site.domain_name != var.site.api_domain_name &&
      trimprefix(var.site.domain_name, "${split(".", var.site.domain_name)[0]}.") ==
      trimprefix(var.site.api_domain_name, "${split(".", var.site.api_domain_name)[0]}.") &&
      can(regex("^arn:aws:acm:us-east-1:${var.account_id}:certificate/[a-f0-9-]{36}$", var.site.certificate_arn)) &&
      var.site.trust_store.bucket == "alergoassist-${var.environment}-releases-${var.account_id}" &&
      var.site.trust_store.key == "web-ingress/cloudflare-ca.pem" &&
      try(trimspace(var.site.trust_store.version) != "" && var.site.trust_store.version != "null", false)
    )
    error_message = "Use sibling HTTPS hostnames, a same-account ACM certificate in us-east-1 and a versioned Web CA bundle in that environment's release bucket."
  }
}

variable "active_release" {
  description = "Full Git SHA of the verified, already uploaded Web release. Null leaves the distribution disabled."
  type        = string
  default     = null

  validation {
    condition     = var.active_release == null || (var.site != null && can(regex("^[a-f0-9]{40}$", var.active_release)))
    error_message = "An active Web release requires the approved site configuration and a lowercase 40-character Git SHA."
  }
}

variable "enable_cloudfront" {
  description = "Explicit opt-in for the existing CloudFront HTTPS edge."
  type        = bool
  default     = false
}
