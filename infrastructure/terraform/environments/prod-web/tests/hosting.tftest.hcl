mock_provider "aws" {}

run "disabled_by_default" {
  command = plan

  variables {
    authorized_account_id = "123456789012"
  }

  assert {
    condition     = output.web_bucket == null
    error_message = "PROD web must not create an HTTP website unless explicitly enabled."
  }
}

run "academic_http_publication_contract" {
  command = plan

  variables {
    authorized_account_id = "123456789012"
    allow_http_website    = true
    active_release        = "0123456789abcdef0123456789abcdef01234567"
  }

  assert {
    condition     = output.publication_contract.http_website && output.publication_contract.requires_https
    error_message = "The explicit HTTP exception must remain visible as an HTTPS requirement."
  }
}
