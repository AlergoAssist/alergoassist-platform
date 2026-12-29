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

run "qa_ec2_internal_alb_discovery_without_cloud_map" {
  command = plan

  variables {
    deployment = merge(var.deployment, {
      appointment_enabled = true
      images = {
        identity = {
          repository = "alergoassist/identity-service"
          digest     = "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        }
        patient = {
          repository = "alergoassist/patient-service"
          digest     = "sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        }
        appointment = {
          repository = "alergoassist/appointment-service"
          digest     = "sha256:cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"
        }
      }
      execution_role_arns = merge(var.deployment.execution_role_arns, {
        appointment = "arn:aws:iam::111111111111:role/MockAppointmentExecutionRole"
      })
      ec2 = merge(var.deployment.ec2, {
        task_cpu    = merge(var.deployment.ec2.task_cpu, { appointment = 512 })
        task_memory = merge(var.deployment.ec2.task_memory, { appointment = 1024 })
      })
      load_balancer = {
        internal_alb_discovery = {
          certificate_arns = {
            identity    = "arn:aws:acm:us-east-1:111111111111:certificate/00000000-0000-0000-0000-000000000001"
            patient     = "arn:aws:acm:us-east-1:111111111111:certificate/00000000-0000-0000-0000-000000000002"
            appointment = "arn:aws:acm:us-east-1:111111111111:certificate/00000000-0000-0000-0000-000000000003"
          }
        }
      }
    })
  }

  assert {
    condition = alltrue([
      length(aws_service_discovery_private_dns_namespace.app) == 0,
      length(module.load_balancer.resources.internal_discovery_listeners) == 3,
      toset(keys(module.load_balancer.resources.internal_discovery_listeners)) == toset(["identity", "patient", "appointment"]),
      length(aws_route53_zone.discovery) == 1,
      toset([for record in aws_route53_record.discovery : record.name]) == toset([
        "identity.qa.example.invalid",
        "patient.qa.example.invalid",
        "appointment.qa.example.invalid",
      ]),
      toset(keys(aws_vpc_security_group_ingress_rule.alb_from_service)) == toset(["appointment/identity", "appointment/patient"]),
      toset(keys(aws_vpc_security_group_egress_rule.service_to_alb)) == toset(["appointment/identity", "appointment/patient"]),
      aws_vpc_security_group_ingress_rule.alb_from_service["appointment/identity"].from_port == local.ports.identity,
      aws_vpc_security_group_ingress_rule.alb_from_service["appointment/patient"].from_port == local.ports.patient,
      toset(keys(module.app_cluster.service_names)) == toset(["identity", "patient", "appointment"]),
    ])
    error_message = "Internal ALB discovery must use three HTTPS listeners and private aliases without creating Cloud Map."
  }
}

run "identity_bootstrap_contract_reaches_runtime_workload" {
  command = plan

  variables {
    deployment = merge(var.deployment, {
      identity_bootstrap = {
        enabled    = true
        first_name = "Initial"
        last_name  = "Administrator"
        email      = "initial-admin@example.invalid"
        username   = "initial-admin"
      }
    })
  }

  assert {
    condition = (
      local.settings.identity_bootstrap.enabled &&
      local.settings.identity_bootstrap.username == "initial-admin" &&
      local.runtime_workloads.identity.secret_fields.IDENTITY_BOOTSTRAP_PASSWORD == "identity_bootstrap_password" &&
      strcontains(one(local.runtime_workloads.identity.command), "identity-bootstrap-password")
    )
    error_message = "Identity bootstrap settings must propagate into the runtime secret mapping and protected password file command."
  }
}
