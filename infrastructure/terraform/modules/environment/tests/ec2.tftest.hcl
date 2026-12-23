mock_provider "aws" {}

variables {
  name       = "qa"
  account_id = "111111111111"
  cidr       = "10.10.0.0/16"
  deployment = {
    databases         = true
    runtime           = "ec2"
    private_endpoints = true
    endpoint_az_count = 1
    start_ec2         = true
    dns_suffix        = "example.invalid"
    execution_role_arns = {
      identity = "arn:aws:iam::111111111111:role/MockIdentityExecutionRole"
      patient  = "arn:aws:iam::111111111111:role/MockPatientExecutionRole"
    }
    ec2 = {
      ami_id        = "ami-0123456789abcdef0"
      instance_type = "t3.medium"
      min_size      = 1
      desired_size  = 1
      max_size      = 1
      task_cpu      = { identity = 512, patient = 512 }
      task_memory   = { identity = 1024, patient = 1024 }
    }
  }
}

run "qa_ec2_active_uses_one_cluster" {
  command = plan

  assert {
    condition     = module.app_cluster.cluster_name == "alergoassist-qa" && module.app_cluster.autoscaling_group_name != null && module.app_cluster.capacity_provider_name != null
    error_message = "Active QA EC2 must expose one ECS cluster, ASG and capacity provider."
  }

  assert {
    condition     = length(module.app_cluster.service_names) == 2 && alltrue([for count in values(module.app_cluster.service_desired_counts) : count == 1])
    error_message = "QA EC2 must keep one independent task service per enabled base microservice."
  }

  assert {
    condition     = !contains(local.services, "consultation")
    error_message = "The old per-service EC2 resources and Consultation must remain absent."
  }

  assert {
    condition     = module.security.egress_rule_counts.dns_udp == 2 && module.security.egress_rule_counts.dns_tcp == 2
    error_message = "Application security groups must have explicit DNS egress rules."
  }
}

run "qa_ec2_inactive_preserves_definitions" {
  command = plan

  variables {
    deployment = merge(var.deployment, { start_ec2 = false, qa_mode = "inactive" })
  }

  assert {
    condition     = module.app_cluster.autoscaling_group_name != null && alltrue([for count in values(module.app_cluster.service_desired_counts) : count == 0])
    error_message = "Inactive QA must preserve ECS services while reducing desired capacity to zero."
  }
}

run "qa_ec2_nat_is_active_only_with_runtime" {
  command = plan

  variables {
    deployment = merge(var.deployment, {
      private_endpoints = false
      nat_gateway       = true
    })
  }

  assert {
    condition     = module.network.nat_enabled && !local.endpoints
    error_message = "The economic QA profile must use one conditional NAT and no interface endpoint fleet."
  }
}

run "qa_ec2_inactive_removes_nat" {
  command = plan

  variables {
    deployment = merge(var.deployment, {
      private_endpoints = false
      nat_gateway       = true
      start_ec2         = false
      qa_mode           = "inactive"
    })
  }

  assert {
    condition     = !module.network.nat_enabled && !local.endpoints
    error_message = "Inactive QA must not retain the NAT gateway or interface endpoints."
  }
}
