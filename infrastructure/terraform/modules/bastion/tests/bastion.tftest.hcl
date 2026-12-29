mock_provider "aws" {
  override_resource {
    target          = aws_subnet.public[0]
    override_during = plan
    values          = { id = "subnet-00000000000000001" }
  }
}

variables {
  name     = "alergoassist-prod"
  vpc_id   = "vpc-00000000000000001"
  vpc_cidr = "10.20.0.0/16"
}

run "disabled_creates_no_resources" {
  command = plan

  assert {
    condition     = length(aws_instance.this) == 0 && length(aws_eip.this) == 0 && length(aws_security_group.this) == 0
    error_message = "A disabled Bastion must not create an instance, EIP or security group."
  }
}

run "enabled_is_private_to_prod_and_restricted" {
  command = plan
  variables {
    enabled     = true
    ami_id      = "ami-0123456789abcdef0"
    key_name    = "alergoassist-prod-admin"
    admin_cidrs = ["203.0.113.10/32"]
  }

  assert {
    condition = alltrue([
      aws_instance.this[0].subnet_id == aws_subnet.public[0].id,
      aws_instance.this[0].instance_type == "t3.micro",
      aws_instance.this[0].metadata_options[0].http_tokens == "required",
      aws_instance.this[0].root_block_device[0].encrypted,
      aws_vpc_security_group_ingress_rule.ssh_ipv4["203.0.113.10/32"].from_port == 22,
      aws_vpc_security_group_ingress_rule.ssh_ipv4["203.0.113.10/32"].cidr_ipv4 != "0.0.0.0/0",
      aws_vpc_security_group_egress_rule.prod_vpc[0].cidr_ipv4 == "10.20.0.0/16",
      length(aws_eip_association.this) == 1,
    ])
    error_message = "An enabled Bastion must use the PROD VPC, IMDSv2, encrypted storage, its EIP and restricted SSH."
  }
}

run "rejects_unrestricted_ssh" {
  command = plan
  variables {
    enabled     = true
    ami_id      = "ami-0123456789abcdef0"
    key_name    = "alergoassist-prod-admin"
    admin_cidrs = ["0.0.0.0/0"]
  }

  expect_failures = [terraform_data.guardrails]
}
