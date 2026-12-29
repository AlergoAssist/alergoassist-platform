mock_provider "aws" {}

run "qa_active_contract" {
  command = plan

  variables {
    environment           = "qa"
    authorized_account_id = "111111111111"
    deployment            = { qa_mode = "active" }
  }

  assert {
    condition     = output.environment == "qa" && output.authorized_account_id == "111111111111" && output.deployment.qa_mode == "active"
    error_message = "QA active mode must be preserved by the platform contract."
  }
}

run "qa_inactive_contract" {
  command = plan

  variables {
    environment           = "qa"
    authorized_account_id = "111111111111"
    deployment            = { qa_mode = "inactive" }
  }

  assert {
    condition     = output.deployment.qa_mode == "inactive"
    error_message = "QA inactive mode must be accepted by the platform contract."
  }
}

run "qa_academic_http_api_contract" {
  command = plan

  variables {
    environment           = "qa"
    authorized_account_id = "111111111111"
    deployment = {
      qa_mode = "active"
      load_balancer = {
        academic_http_api = true
      }
    }
  }

  assert {
    condition     = output.deployment.load_balancer.academic_http_api
    error_message = "The platform contract must preserve the QA academic HTTP API flag for the environment module."
  }
}

run "reject_invalid_account_id" {
  command = plan

  variables {
    environment           = "qa"
    authorized_account_id = "not-an-account"
    deployment            = { qa_mode = "active" }
  }

  expect_failures = [terraform_data.contract]
}

run "reject_inactive_prod_mode" {
  command = plan

  variables {
    environment           = "prod"
    authorized_account_id = "222222222222"
    deployment            = { qa_mode = "inactive" }
  }

  expect_failures = [terraform_data.contract]
}
