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

variable "authorized_account_id" {
  description = "AWS account authorized for QA release storage. Supply explicitly for the replacement QA account."
  type        = string

  validation {
    condition     = can(regex("^[0-9]{12}$", var.authorized_account_id))
    error_message = "authorized_account_id must be a twelve-digit AWS account ID."
  }
}

variable "release_bucket_name" {
  description = "Private versioned release bucket created in the authorized QA account."
  type        = string

  validation {
    condition     = can(regex("^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$", var.release_bucket_name))
    error_message = "release_bucket_name must be a valid S3 bucket name."
  }
}

resource "aws_s3_bucket" "releases" {
  bucket        = var.release_bucket_name
  force_destroy = false

  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_s3_bucket_public_access_block" "releases" {
  bucket = aws_s3_bucket.releases.id

  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_ownership_controls" "releases" {
  bucket = aws_s3_bucket.releases.id

  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "releases" {
  bucket = aws_s3_bucket.releases.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_versioning" "releases" {
  bucket = aws_s3_bucket.releases.id

  versioning_configuration {
    status = "Enabled"
  }
}

resource "aws_s3_bucket_policy" "releases" {
  bucket = aws_s3_bucket.releases.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid       = "DenyInsecureTransport"
      Effect    = "Deny"
      Principal = "*"
      Action    = "s3:*"
      Resource  = [aws_s3_bucket.releases.arn, "${aws_s3_bucket.releases.arn}/*"]
      Condition = {
        Bool = { "aws:SecureTransport" = "false" }
      }
    }]
  })
}

output "release_bucket" {
  description = "Private QA bucket for release JARs and manifests."
  value       = aws_s3_bucket.releases.bucket
}
