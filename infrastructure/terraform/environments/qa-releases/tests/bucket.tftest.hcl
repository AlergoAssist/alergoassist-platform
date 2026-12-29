mock_provider "aws" {}

variables {
  authorized_account_id = "111111111111"
  release_bucket_name   = "alergoassist-qa-v2-releases-test"
}

override_resource {
  target          = aws_s3_bucket.releases
  override_during = plan
  values = {
    id  = "alergoassist-qa-v2-releases-test"
    arn = "arn:aws:s3:::alergoassist-qa-v2-releases-test"
  }
}

run "private_release_bucket" {
  command = plan

  assert {
    condition     = output.release_bucket == "alergoassist-qa-v2-releases-test" && !aws_s3_bucket.releases.force_destroy
    error_message = "The QA release bucket must use its dedicated name and prevent forced removal of stored releases."
  }

  assert {
    condition = (
      aws_s3_bucket_public_access_block.releases.block_public_acls &&
      aws_s3_bucket_public_access_block.releases.block_public_policy &&
      aws_s3_bucket_public_access_block.releases.ignore_public_acls &&
      aws_s3_bucket_public_access_block.releases.restrict_public_buckets &&
      aws_s3_bucket_ownership_controls.releases.rule[0].object_ownership == "BucketOwnerEnforced"
    )
    error_message = "The bucket must block public access and enforce ownership without ACLs."
  }

  assert {
    condition = (
      one(one(aws_s3_bucket_server_side_encryption_configuration.releases.rule).apply_server_side_encryption_by_default).sse_algorithm == "AES256" &&
      aws_s3_bucket_versioning.releases.versioning_configuration[0].status == "Enabled" &&
      aws_s3_bucket_lifecycle_configuration.releases.rule[0].status == "Enabled" &&
      aws_s3_bucket_lifecycle_configuration.releases.rule[1].status == "Enabled"
    )
    error_message = "The release bucket must use SSE-S3 and keep object versions."
  }

  assert {
    condition = jsondecode(aws_s3_bucket_policy.releases.policy) == jsondecode(jsonencode({
      Version = "2012-10-17"
      Statement = [{
        Sid       = "DenyInsecureTransport"
        Effect    = "Deny"
        Principal = "*"
        Action    = "s3:*"
        Resource = [
          "arn:aws:s3:::alergoassist-qa-v2-releases-test",
          "arn:aws:s3:::alergoassist-qa-v2-releases-test/*",
        ]
        Condition = {
          Bool = { "aws:SecureTransport" = "false" }
        }
      }]
    }))
    error_message = "The bucket policy must deny insecure access to the bucket and its objects without granting access."
  }
}
