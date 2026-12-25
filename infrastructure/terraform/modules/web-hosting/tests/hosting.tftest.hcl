mock_provider "aws" {}

variables {
  environment = "qa"
  account_id  = "533267218013"
}

run "disabled_without_public_inputs" {
  command = plan

  assert {
    condition = (
      length(aws_cloudfront_distribution.web) == 0 &&
      length(aws_cloudfront_trust_store.web) == 0 &&
      output.web_bucket == "alergoassist-qa-web-533267218013"
    )
    error_message = "The isolated Web stack must stay disabled while the domain and release are unavailable."
  }
}

run "private_origin_and_cloudflare_mtls" {
  command = plan

  override_resource {
    target          = aws_cloudfront_distribution.web[0]
    override_during = plan
    values = {
      arn = "arn:aws:cloudfront::533267218013:distribution/EQA123"
    }
  }

  variables {
    active_release    = "dc2eac93410388840ced2eff31bd85025286973a"
    enable_cloudfront = true
    site = {
      domain_name     = "web.example.test"
      api_domain_name = "api.example.test"
      certificate_arn = "arn:aws:acm:us-east-1:533267218013:certificate/00000000-0000-0000-0000-000000000000"
      trust_store = {
        bucket  = "alergoassist-qa-releases-533267218013"
        key     = "web-ingress/cloudflare-ca.pem"
        version = "mock-version"
      }
    }
  }

  assert {
    condition = (
      aws_s3_bucket_public_access_block.web.block_public_acls &&
      aws_s3_bucket_public_access_block.web.block_public_policy &&
      aws_s3_bucket_public_access_block.web.ignore_public_acls &&
      aws_s3_bucket_public_access_block.web.restrict_public_buckets &&
      one(aws_s3_bucket_ownership_controls.web.rule).object_ownership == "BucketOwnerEnforced" &&
      one(one(aws_s3_bucket_server_side_encryption_configuration.web.rule).apply_server_side_encryption_by_default).sse_algorithm == "AES256" &&
      one(aws_s3_bucket_versioning.web.versioning_configuration).status == "Enabled"
    )
    error_message = "S3 must remain private, encrypted, versioned, and free of ACLs."
  }

  assert {
    condition = (
      aws_cloudfront_origin_access_control.web[0].signing_behavior == "always" &&
      aws_cloudfront_origin_access_control.web[0].signing_protocol == "sigv4" &&
      one(aws_cloudfront_distribution.web[0].origin).domain_name == "alergoassist-qa-web-533267218013.s3.us-east-1.amazonaws.com" &&
      jsondecode(aws_s3_bucket_policy.web.policy).Statement[0].Condition.Bool["aws:SecureTransport"] == "false" &&
      jsondecode(aws_s3_bucket_policy.web.policy).Statement[1].Principal.Service == "cloudfront.amazonaws.com" &&
      jsondecode(aws_s3_bucket_policy.web.policy).Statement[1].Action == "s3:GetObject" &&
      jsondecode(aws_s3_bucket_policy.web.policy).Statement[1].Condition.StringEquals["AWS:SourceArn"] == "arn:aws:cloudfront::533267218013:distribution/EQA123" &&
      toset(jsondecode(aws_s3_bucket_policy.web.policy).Statement[1].Resource) == toset([
        "arn:aws:s3:::alergoassist-qa-web-533267218013/releases/*/index.html",
        "arn:aws:s3:::alergoassist-qa-web-533267218013/releases/*/assets/*"
      ])
    )
    error_message = "Only the designated distribution can read Web content with OAC over TLS."
  }

  assert {
    condition = (
      aws_cloudfront_distribution.web[0].enabled &&
      one(aws_cloudfront_distribution.web[0].aliases) == "web.example.test" &&
      one(aws_cloudfront_distribution.web[0].viewer_mtls_config).mode == "verify" &&
      !one(one(aws_cloudfront_distribution.web[0].viewer_mtls_config).trust_store_config).ignore_certificate_expiry &&
      one(aws_cloudfront_distribution.web[0].viewer_certificate).minimum_protocol_version == "TLSv1.2_2021" &&
      one(aws_cloudfront_distribution.web[0].default_cache_behavior).viewer_protocol_policy == "https-only" &&
      toset(one(aws_cloudfront_distribution.web[0].default_cache_behavior).allowed_methods) == toset(["GET", "HEAD"]) &&
      one(one(aws_cloudfront_trust_store.web[0].ca_certificates_bundle_source).ca_certificates_bundle_s3_location).version == "mock-version" &&
      aws_cloudfront_cache_policy.web[0].min_ttl == 0 &&
      one(one(aws_cloudfront_cache_policy.web[0].parameters_in_cache_key_and_forwarded_to_origin).cookies_config).cookie_behavior == "none" &&
      length(aws_cloudfront_distribution.web[0].custom_error_response) == 0 &&
      output.active_release == "dc2eac93410388840ced2eff31bd85025286973a"
    )
    error_message = "Publication must require Cloudflare mTLS, HTTPS, and a verified release while respecting origin cache controls."
  }
}

run "reject_invalid_release_sha" {
  command = plan

  variables {
    active_release = "not-a-sha"
  }

  expect_failures = [var.active_release]
}

run "private_origin_with_default_cloudfront_certificate" {
  command = plan

  variables {
    active_release    = "dc2eac93410388840ced2eff31bd85025286973a"
    enable_cloudfront = true
    site              = null
  }

  assert {
    condition = (
      length(aws_cloudfront_distribution.web) == 1 &&
      length(aws_cloudfront_trust_store.web) == 0 &&
      length(aws_cloudfront_distribution.web[0].aliases) == 0 &&
      one(aws_cloudfront_distribution.web[0].viewer_certificate).cloudfront_default_certificate &&
      one(aws_cloudfront_distribution.web[0].viewer_certificate).minimum_protocol_version == "TLSv1.2_2021" &&
      aws_cloudfront_origin_access_control.web[0].signing_behavior == "always"
    )
    error_message = "The default CloudFront hostname must use HTTPS, OAC and no custom-domain trust store."
  }
}

run "production_module_reuse" {
  command = plan

  variables {
    environment = "prod"
    account_id  = "767398101419"
  }

  assert {
    condition     = output.web_bucket == "alergoassist-prod-web-767398101419" && length(aws_cloudfront_distribution.web) == 0
    error_message = "The module must derive a separate bucket and default to a disabled distribution for PROD."
  }
}
