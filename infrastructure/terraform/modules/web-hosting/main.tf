locals {
  name        = "alergoassist-${var.environment}-web"
  bucket_name = "${local.name}-${var.account_id}"
  bucket_arn  = "arn:aws:s3:::${local.bucket_name}"
  origin_id   = "private-web-bucket"
  enabled     = var.enable_cloudfront && var.site != null && var.active_release != null
}

# Academy denies the provider's Object Lock read on aws_s3_bucket in QA.
# Bootstrap the dedicated bucket separately and manage its controls here.
resource "aws_s3_bucket_public_access_block" "web" {
  bucket                  = local.bucket_name
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_ownership_controls" "web" {
  bucket = local.bucket_name

  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "web" {
  bucket = local.bucket_name

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_versioning" "web" {
  bucket = local.bucket_name

  versioning_configuration {
    status = "Enabled"
  }
}

resource "aws_cloudfront_origin_access_control" "web" {
  count                             = local.enabled ? 1 : 0
  name                              = local.name
  origin_access_control_origin_type = "s3"
  signing_behavior                  = "always"
  signing_protocol                  = "sigv4"
}

resource "aws_cloudfront_cache_policy" "web" {
  count       = local.enabled ? 1 : 0
  name        = local.name
  min_ttl     = 0
  default_ttl = 0
  max_ttl     = 31536000

  parameters_in_cache_key_and_forwarded_to_origin {
    enable_accept_encoding_brotli = true
    enable_accept_encoding_gzip   = true

    cookies_config {
      cookie_behavior = "none"
    }

    headers_config {
      header_behavior = "none"
    }

    query_strings_config {
      query_string_behavior = "none"
    }
  }
}

resource "aws_cloudfront_response_headers_policy" "web" {
  count = local.enabled ? 1 : 0
  name  = local.name

  security_headers_config {
    content_security_policy {
      content_security_policy = "base-uri 'none'; frame-ancestors 'none'; object-src 'none'; connect-src ${var.site == null ? "'none'" : "https://${var.site.api_domain_name}"}"
      override                = true
    }

    content_type_options {
      override = true
    }

    frame_options {
      frame_option = "DENY"
      override     = true
    }

    referrer_policy {
      referrer_policy = "no-referrer"
      override        = true
    }

    strict_transport_security {
      access_control_max_age_sec = 31536000
      include_subdomains         = false
      preload                    = false
      override                   = true
    }
  }
}

resource "aws_cloudfront_function" "web" {
  count   = local.enabled ? 1 : 0
  name    = local.name
  runtime = "cloudfront-js-2.0"
  publish = true
  code = templatefile("${path.module}/viewer-request.js.tftpl", {
    hostname = var.site == null ? "" : var.site.domain_name
    release  = var.active_release == null ? "" : var.active_release
  })
}

resource "aws_cloudfront_trust_store" "web" {
  count = local.enabled ? 1 : 0
  name  = local.name

  ca_certificates_bundle_source {
    ca_certificates_bundle_s3_location {
      bucket  = var.site.trust_store.bucket
      key     = var.site.trust_store.key
      region  = "us-east-1"
      version = var.site.trust_store.version
    }
  }
}

resource "aws_cloudfront_distribution" "web" {
  count           = local.enabled ? 1 : 0
  enabled         = true
  aliases         = var.site == null ? [] : [var.site.domain_name]
  comment         = local.name
  is_ipv6_enabled = true
  http_version    = "http2"
  price_class     = "PriceClass_100"

  origin {
    domain_name              = "${local.bucket_name}.s3.us-east-1.amazonaws.com"
    origin_id                = local.origin_id
    origin_access_control_id = aws_cloudfront_origin_access_control.web[0].id

    s3_origin_config {
      origin_access_identity = ""
    }
  }

  default_cache_behavior {
    target_origin_id           = local.origin_id
    viewer_protocol_policy     = "https-only"
    allowed_methods            = ["GET", "HEAD"]
    cached_methods             = ["GET", "HEAD"]
    compress                   = true
    cache_policy_id            = aws_cloudfront_cache_policy.web[0].id
    response_headers_policy_id = aws_cloudfront_response_headers_policy.web[0].id

    function_association {
      event_type   = "viewer-request"
      function_arn = aws_cloudfront_function.web[0].arn
    }
  }

  restrictions {
    geo_restriction {
      restriction_type = "none"
    }
  }

  viewer_certificate {
    cloudfront_default_certificate = var.site == null
    acm_certificate_arn            = try(var.site.certificate_arn, null)
    ssl_support_method             = var.site == null ? null : "sni-only"
    minimum_protocol_version       = var.site == null ? "TLSv1" : "TLSv1.2_2021"
  }

  dynamic "viewer_mtls_config" {
    for_each = aws_cloudfront_trust_store.web
    content {
      mode = "verify"

      trust_store_config {
        trust_store_id            = viewer_mtls_config.value.id
        ignore_certificate_expiry = false
      }
    }
  }

  depends_on = [
    aws_s3_bucket_public_access_block.web,
    aws_s3_bucket_ownership_controls.web,
    aws_s3_bucket_server_side_encryption_configuration.web,
    aws_s3_bucket_versioning.web,
  ]

  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_s3_bucket_policy" "web" {
  bucket = local.bucket_name
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = concat([
      {
        Sid       = "DenyInsecureTransport"
        Effect    = "Deny"
        Principal = "*"
        Action    = "s3:*"
        Resource  = [local.bucket_arn, "${local.bucket_arn}/*"]
        Condition = {
          Bool = { "aws:SecureTransport" = "false" }
        }
        }], local.enabled ? [{
        Sid       = "ReadPublishedWebContent"
        Effect    = "Allow"
        Principal = { Service = "cloudfront.amazonaws.com" }
        Action    = "s3:GetObject"
        Resource  = ["${local.bucket_arn}/releases/*/index.html", "${local.bucket_arn}/releases/*/assets/*"]
        Condition = {
          StringEquals = { "AWS:SourceArn" = try(aws_cloudfront_distribution.web[0].arn, null) }
        }
    }] : [])
  })
}

output "web_bucket" {
  description = "Precreated private bucket dedicated to this environment's Web artifacts."
  value       = local.bucket_name
}

output "distribution_id" {
  description = "CloudFront distribution ID for readiness checks."
  value       = try(aws_cloudfront_distribution.web[0].id, null)
}

output "distribution_dns_name" {
  description = "CloudFront DNS target for the approved proxied Cloudflare Web record."
  value       = try(aws_cloudfront_distribution.web[0].domain_name, null)
}

output "active_release" {
  description = "Git SHA served by the viewer request handler."
  value       = var.active_release
}
