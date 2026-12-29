mock_provider "aws" {}

run "qa_two_az_private_network" {
  command = plan

  variables {
    name              = "alergoassist-qa"
    account_id        = "111111111111"
    cidr              = "10.10.0.0/16"
    az_ids            = ["use1-az1", "use1-az2"]
    request_peering   = false
    route_peering     = false
    bastion_ip        = null
    ad                = null
    shared_account_id = "222222222222"
    shared_vpc_id     = "vpc-shared"
    shared_cidr       = "172.31.0.0/16"
  }

  assert {
    condition = (
      aws_vpc.this.cidr_block == "10.10.0.0/16" &&
      length(aws_subnet.app) == 2 &&
      length(aws_subnet.data) == 2 &&
      length(aws_vpc_peering_connection.shared) == 0
    )
    error_message = "QA must use two private app/data AZ pairs without implicit peering."
  }
}

run "prod_three_az_network" {
  command = plan

  variables {
    name              = "alergoassist-prod"
    account_id        = "333333333333"
    cidr              = "10.20.0.0/16"
    az_ids            = ["use1-az1", "use1-az2", "use1-az4"]
    request_peering   = false
    route_peering     = false
    bastion_ip        = null
    ad                = null
    shared_account_id = "222222222222"
    shared_vpc_id     = "vpc-shared"
    shared_cidr       = "172.31.0.0/16"
  }

  assert {
    condition     = length(aws_subnet.app) == 3 && length(aws_subnet.data) == 3
    error_message = "PROD must accept a two or three AZ topology."
  }
}

run "reject_shared_cidr_overlap" {
  command = plan

  variables {
    name              = "alergoassist-qa"
    account_id        = "111111111111"
    cidr              = "172.31.0.0/16"
    az_ids            = ["use1-az1", "use1-az2"]
    request_peering   = false
    route_peering     = false
    bastion_ip        = null
    ad                = null
    shared_account_id = "222222222222"
    shared_vpc_id     = "vpc-shared"
    shared_cidr       = "172.31.0.0/16"
  }

  expect_failures = [terraform_data.guardrails]
}

run "reject_single_az_network" {
  command = plan

  variables {
    name              = "alergoassist-qa"
    account_id        = "111111111111"
    cidr              = "10.10.0.0/16"
    az_ids            = ["use1-az1"]
    request_peering   = false
    route_peering     = false
    bastion_ip        = null
    ad                = null
    shared_account_id = "222222222222"
    shared_vpc_id     = "vpc-shared"
    shared_cidr       = "172.31.0.0/16"
  }

  expect_failures = [terraform_data.guardrails]
}
