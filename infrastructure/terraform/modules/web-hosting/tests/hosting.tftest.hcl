mock_provider "aws" {}

variables {
  environment = "qa"
  account_id  = "533267218013"
}

run "public_s3_website_contract" {
  command = plan

  override_resource {
    target          = aws_s3_bucket_website_configuration.web
    override_during = plan
    values = {
      website_endpoint = "alergoassist-qa-web-533267218013.s3-website.us-east-1.amazonaws.com"
    }
  }

  assert {
    condition = (
      output.web_bucket == "alergoassist-qa-web-533267218013" &&
      output.website_url == "http://alergoassist-qa-web-533267218013.s3-website.us-east-1.amazonaws.com" &&
      terraform_data.bucket.input.name == "alergoassist-qa-web-533267218013" &&
      aws_s3_bucket_ownership_controls.web.rule[0].object_ownership == "BucketOwnerEnforced" &&
      aws_s3_bucket_public_access_block.web.block_public_acls &&
      !aws_s3_bucket_public_access_block.web.block_public_policy &&
      aws_s3_bucket_public_access_block.web.ignore_public_acls &&
      !aws_s3_bucket_public_access_block.web.restrict_public_buckets &&
      aws_s3_bucket_website_configuration.web.index_document[0].suffix == "index.html" &&
      aws_s3_bucket_website_configuration.web.error_document[0].key == "index.html"
    )
    error_message = "The QA Web module must expose only the explicit public S3 Website contract."
  }

  assert {
    condition = (
      one(aws_s3_bucket_server_side_encryption_configuration.web.rule).apply_server_side_encryption_by_default[0].sse_algorithm == "AES256" &&
      aws_s3_bucket_versioning.web.versioning_configuration[0].status == "Enabled" &&
      jsondecode(aws_s3_bucket_policy.web.policy).Statement[0].Principal == "*" &&
      jsondecode(aws_s3_bucket_policy.web.policy).Statement[0].Action == "s3:GetObject" &&
      jsondecode(aws_s3_bucket_policy.web.policy).Statement[0].Resource == "arn:aws:s3:::alergoassist-qa-web-533267218013/*"
    )
    error_message = "The Website bucket must remain encrypted, versioned and readable only through object GETs."
  }
}

run "production_uses_separate_bucket" {
  command = plan

  variables {
    environment = "prod"
    account_id  = "767398101419"
  }

  override_resource {
    target          = aws_s3_bucket_website_configuration.web
    override_during = plan
    values = {
      website_endpoint = "alergoassist-prod-web-767398101419.s3-website.us-east-1.amazonaws.com"
    }
  }

  assert {
    condition = (
      output.web_bucket == "alergoassist-prod-web-767398101419" &&
      output.website_url == "http://alergoassist-prod-web-767398101419.s3-website.us-east-1.amazonaws.com" &&
      terraform_data.bucket.input.name == "alergoassist-prod-web-767398101419"
    )
    error_message = "Production must have a separate bucket and must not inherit QA naming."
  }
}

run "reject_invalid_release_metadata" {
  command = plan

  variables {
    active_release = "not-a-sha"
  }

  expect_failures = [var.active_release]
}
