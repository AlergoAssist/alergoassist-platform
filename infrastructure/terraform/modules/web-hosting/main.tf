locals {
  name        = "alergoassist-${var.environment}-web"
  bucket_name = "${local.name}-${var.account_id}"
  bucket_arn  = "arn:aws:s3:::${local.bucket_name}"
  region      = data.aws_region.current.region
  location    = local.region == "us-east-1" ? "" : " --create-bucket-configuration LocationConstraint=${local.region}"
}

data "aws_region" "current" {}

resource "terraform_data" "bucket" {
  input = {
    name   = local.bucket_name
    region = local.region
  }

  provisioner "local-exec" {
    command = "aws s3api create-bucket --bucket ${self.input.name} --region ${self.input.region}${local.location} || aws s3api head-bucket --bucket ${self.input.name} --region ${self.input.region} --expected-bucket-owner ${var.account_id}"
    environment = {
      AWS_PAGER = ""
    }
  }

  lifecycle {
    prevent_destroy = true
  }
}

removed {
  from = aws_s3_bucket.web

  lifecycle {
    destroy = false
  }
}

resource "aws_s3_bucket_ownership_controls" "web" {
  bucket = terraform_data.bucket.output.name

  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_public_access_block" "web" {
  bucket                  = terraform_data.bucket.output.name
  block_public_acls       = true
  block_public_policy     = false
  ignore_public_acls      = true
  restrict_public_buckets = false
}

resource "aws_s3_bucket_server_side_encryption_configuration" "web" {
  bucket = terraform_data.bucket.output.name

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_versioning" "web" {
  bucket = terraform_data.bucket.output.name

  versioning_configuration {
    status = "Enabled"
  }
}

resource "aws_s3_bucket_website_configuration" "web" {
  bucket = terraform_data.bucket.output.name

  index_document {
    suffix = "index.html"
  }

  error_document {
    key = "index.html"
  }
}

resource "aws_s3_bucket_policy" "web" {
  bucket = terraform_data.bucket.output.name
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid       = "PublicReadOfStaticWebContent"
      Effect    = "Allow"
      Principal = "*"
      Action    = "s3:GetObject"
      Resource  = "${local.bucket_arn}/*"
    }]
  })

  depends_on = [aws_s3_bucket_public_access_block.web]
}

output "web_bucket" {
  description = "Dedicated public QA Web bucket. Do not upload secrets or real data."
  value       = local.bucket_name
}

output "website_url" {
  description = "HTTP S3 Website endpoint for the academic QA profile."
  value       = "http://${aws_s3_bucket_website_configuration.web.website_endpoint}"
}

output "distribution_id" {
  value = null
}

output "distribution_dns_name" {
  value = null
}

output "active_release" {
  value = var.active_release
}
