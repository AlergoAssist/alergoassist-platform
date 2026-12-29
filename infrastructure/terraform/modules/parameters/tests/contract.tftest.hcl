mock_provider "aws" {}

variables {
  environment = "qa"
  parameters = {
    "network/vpc_id" = {
      value   = "vpc-mock"
      enabled = true
    }
    "ecs/cluster_name" = {
      value   = "alergoassist-qa"
      enabled = false
    }
  }
}

run "publishes_only_enabled_non_sensitive_contracts" {
  command = plan

  assert {
    condition     = length(aws_ssm_parameter.contract) == 1 && aws_ssm_parameter.contract["network/vpc_id"].name == "/alergoassist/qa/network/vpc_id" && aws_ssm_parameter.contract["network/vpc_id"].type == "String"
    error_message = "Only enabled infrastructure references may be published to SSM."
  }
}
