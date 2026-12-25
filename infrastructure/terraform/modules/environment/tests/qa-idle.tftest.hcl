mock_provider "aws" {
  mock_resource "aws_ecs_task_definition" {
    defaults = { arn = "arn:aws:ecs:us-east-1:533267218013:task-definition/mock:1" }
  }

  mock_resource "aws_cloudwatch_log_group" {
    defaults = { arn = "arn:aws:logs:us-east-1:533267218013:log-group:/alergoassist/qa/mock" }
  }

  mock_resource "aws_lb" {
    defaults = { arn = "arn:aws:elasticloadbalancing:us-east-1:533267218013:loadbalancer/net/mock/0000000000000000" }
  }

  mock_resource "aws_lb_listener" {
    defaults = { arn = "arn:aws:elasticloadbalancing:us-east-1:533267218013:listener/app/mock/1111111111111111/2222222222222222" }
  }

  mock_resource "aws_lb_target_group" {
    defaults = { arn = "arn:aws:elasticloadbalancing:us-east-1:533267218013:targetgroup/mock-nlb/0000000000000000" }
  }

  mock_resource "aws_db_instance" {
    defaults = {
      master_user_secret = [{
        secret_arn    = "arn:aws:secretsmanager:us-east-1:533267218013:secret:mock-rds-admin"
        secret_status = "active"
      }]
    }
  }
}

override_resource {
  target = module.load_balancer.aws_lb_target_group.app["identity"]
  values = { arn = "arn:aws:elasticloadbalancing:us-east-1:533267218013:targetgroup/mock-identity/1111111111111111" }
}

override_resource {
  target = module.load_balancer.aws_lb_target_group.app["patient"]
  values = { arn = "arn:aws:elasticloadbalancing:us-east-1:533267218013:targetgroup/mock-patient/2222222222222222" }
}

variables {
  name       = "qa"
  account_id = "533267218013"
  cidr       = "10.10.0.0/16"
  deployment = {
    request_peering             = true
    route_peering               = true
    bastion_ip                  = "172.31.0.10"
    databases                   = true
    runtime                     = "fargate"
    start_fargate               = true
    private_endpoints           = true
    dns_suffix                  = "alergoassist.internal"
    patient_identity_private_ca = true
    prepare_http_api_endpoint   = true
    private_nlb_discovery       = true
    execution_role_arns = {
      identity = "arn:aws:iam::533267218013:role/MockIdentityExecutionRole"
      patient  = "arn:aws:iam::533267218013:role/MockPatientExecutionRole"
    }
  }
}

run "detach_private_discovery_at_zero" {
  command = plan

  variables {
    deployment = merge(var.deployment, {
      start_fargate     = false
      private_endpoints = false
      private_nlb_state = "detached"
    })
  }

  assert {
    condition = (
      alltrue([for service in aws_ecs_service.app : length(service.load_balancer) == 0]) &&
      length(aws_route53_record.discovery) == 0 &&
      length(aws_route53_zone.discovery) == 1 &&
      length(aws_lb.discovery) == 1 &&
      length(aws_lb_listener.discovery) == 2 &&
      length(aws_lb_target_group.discovery) == 2 &&
      length(aws_vpc_endpoint.interface) == 0
    )
    error_message = "Detach the service targets and aliases before removing the NLB."
  }
}

run "remove_idle_nlb_and_retain_state" {
  command = apply

  variables {
    deployment = merge(var.deployment, {
      start_fargate     = false
      private_endpoints = false
      private_nlb_state = "removed"
    })
  }

  assert {
    condition = (
      length(aws_lb.discovery) == 0 &&
      length(aws_route53_record.discovery) == 0 &&
      length(aws_route53_zone.discovery) == 1 &&
      length(aws_service_discovery_private_dns_namespace.app) == 0 &&
      length(aws_ecs_service.app) == 2 &&
      length(aws_ecs_task_definition.app) == 2 &&
      alltrue([for target in aws_appautoscaling_target.app : target.min_capacity == 0 && target.max_capacity == 0]) &&
      length(aws_vpc_endpoint.s3) == 1 &&
      length(module.database[0].instance_ids) == 1 &&
      module.api_gateway.resources.api[0].disable_execute_api_endpoint
    )
    error_message = "Paid resource removal must retain private workload state, the service zone, and the disabled API."
  }
}

run "restore_dependencies_at_zero" {
  command = plan

  variables {
    deployment = merge(var.deployment, { start_fargate = false })
  }

  assert {
    condition = (
      length(aws_lb.discovery) == 1 &&
      length(aws_route53_record.discovery) == 2 &&
      alltrue([for service in aws_ecs_service.app : length(service.load_balancer) == 1 &&
      service.desired_count == 0 && !service.network_configuration[0].assign_public_ip]) &&
      length(aws_vpc_endpoint.interface) == 4 &&
      toset(keys(local.ingress_ports)) == toset(["identity", "patient"]) &&
      length(aws_service_discovery_private_dns_namespace.app) == 0
    )
    error_message = "The working private dependencies must be restorable in Terraform while tasks stay at zero."
  }
}

run "reject_running_qa_with_removed_nlb" {
  command = plan

  variables {
    deployment = merge(var.deployment, { private_nlb_state = "removed" })
  }

  expect_failures = [terraform_data.guardrails]
}

run "prepare_qa_pages_with_private_nlb_and_closed_endpoint" {
  command = apply

  variables {
    qa_pages_origin_secret = format("%064x", 0)
    deployment = merge(var.deployment, {
      http_api             = {}
      cors_allowed_origins = ["https://alergoassist-qa.pages.dev"]
      start_fargate        = false
      load_balancer = {
        qa_pages = {
          discovery_certificate_arns = {
            identity = "arn:aws:acm:us-east-1:533267218013:certificate/11111111-1111-1111-1111-111111111111"
            patient  = "arn:aws:acm:us-east-1:533267218013:certificate/22222222-2222-2222-2222-222222222222"
          }
        }
      }
    })
  }

  assert {
    condition = (
      module.api_gateway.resources.api[0].disable_execute_api_endpoint &&
      module.api_gateway.resources.stage[0].name == "$default" &&
      length(module.api_gateway.resources.alb_integrations[0].tls_config) == 0 &&
      module.api_gateway.resources.alb_integrations[0].integration_uri == module.load_balancer.resources.qa_pages_listener[0].arn &&
      module.api_gateway.resources.alb_integrations[0].request_parameters == tomap({ "overwrite:path" = "$request.path" }) &&
      length(module.api_gateway.resources.nlb_integrations) == 0 &&
      length(module.load_balancer.resources.https_listener) == 0 &&
      module.load_balancer.resources.alb[0].internal &&
      module.load_balancer.resources.alb[0].desync_mitigation_mode == "defensive" &&
      one(module.load_balancer.resources.qa_pages_listener[0].default_action).fixed_response[0].status_code == "403" &&
      module.api_gateway.resources.alb_ingress_rules[0].from_port == 80 &&
      module.api_gateway.resources.alb_ingress_rules[0].referenced_security_group_id == module.api_gateway.resources.security_group[0].id
    )
    error_message = "Prepare the closed QA endpoint and grant only its VPC link the HTTP listener port."
  }

  assert {
    condition = (
      length(module.load_balancer.resources.listener_rules) == length(local.api_paths) &&
      length(module.api_gateway.resources.routes) == 24 &&
      alltrue([for rule in module.load_balancer.resources.listener_rules : (
        rule.listener_arn == module.load_balancer.resources.qa_pages_listener[0].arn &&
        !contains(flatten([for condition in rule.condition : [for method in condition.http_request_method : tolist(method.values)]]), "OPTIONS") &&
        flatten([for condition in rule.condition : [for header in condition.http_header : header.http_header_name]]) == ["X-Alergoassist-Origin"] &&
        nonsensitive(contains(flatten([for condition in rule.condition : [for header in condition.http_header : tolist(header.values)]]), var.qa_pages_origin_secret))
      )]) &&
      alltrue([for route in module.api_gateway.resources.routes : (
        !startswith(route.route_key, "OPTIONS ") &&
        !can(regex("(^|/)(internal|actuator|swagger|admin)(/|$)", route.route_key))
      )]) &&
      alltrue([for key, listener in module.load_balancer.resources.qa_discovery_listeners : (
        listener.port == local.ports[key] && listener.protocol == "HTTPS" &&
        one(listener.default_action).target_group_arn == module.load_balancer.resources.target_groups[key].arn &&
        aws_vpc_security_group_ingress_rule.alb_from_bastion[key].from_port == local.ports[key]
      )]) &&
      aws_vpc_security_group_ingress_rule.alb_from_patient[0].from_port == local.ports.identity &&
      alltrue([for record in aws_route53_record.discovery : record.alias[0].name == aws_lb.discovery[0].dns_name]) &&
      alltrue([for service in aws_ecs_service.app : length(service.load_balancer) == 2])
    )
    error_message = "Require the origin header on every web route and keep NLB discovery while preparing the private HTTPS listeners."
  }

  assert {
    condition = (
      length(aws_appautoscaling_policy.app) == 4 &&
      length(aws_appautoscaling_target.app) == 2 &&
      alltrue([for target in aws_appautoscaling_target.app : (
        target.min_capacity == 0 && target.max_capacity == 0 &&
        one(target.suspended_state).dynamic_scaling_in_suspended &&
        one(target.suspended_state).dynamic_scaling_out_suspended &&
        one(target.suspended_state).scheduled_scaling_suspended
      )])
    )
    error_message = "Keep both scaling policies per service while QA capacity and scaling remain suspended."
  }
}

run "cut_over_qa_pages_and_keep_private_state" {
  command = apply

  variables {
    qa_pages_origin_secret = format("%064x", 0)
    deployment = merge(var.deployment, {
      http_api             = {}
      cors_allowed_origins = ["https://alergoassist-qa.pages.dev"]
      private_nlb_state    = "removed"
      load_balancer = {
        qa_pages = {
          discovery_certificate_arns = {
            identity = "arn:aws:acm:us-east-1:533267218013:certificate/11111111-1111-1111-1111-111111111111"
            patient  = "arn:aws:acm:us-east-1:533267218013:certificate/22222222-2222-2222-2222-222222222222"
          }
          use_alb_discovery  = true
          enable_execute_api = true
        }
      }
    })
  }

  assert {
    condition = (
      !module.api_gateway.resources.api[0].disable_execute_api_endpoint &&
      length(aws_lb.discovery) == 0 &&
      length(aws_route53_zone.discovery) == 1 &&
      length(aws_route53_record.discovery) == 2 &&
      alltrue([for record in aws_route53_record.discovery : record.alias[0].name == module.load_balancer.resources.alb[0].dns_name]) &&
      alltrue([for key, service in aws_ecs_service.app : one(service.load_balancer).target_group_arn == module.load_balancer.resources.target_groups[key].arn]) &&
      length(module.database[0].instance_ids) == 1 &&
      length(aws_vpc_endpoint.s3) == 1
    )
    error_message = "After approval, open the QA endpoint and switch the existing private zone to the ALB without removing data resources."
  }
}

run "reject_qa_pages_without_origin_secret" {
  command = plan

  variables {
    deployment = merge(var.deployment, {
      http_api             = {}
      cors_allowed_origins = ["https://alergoassist-qa.pages.dev"]
      load_balancer = {
        qa_pages = {
          discovery_certificate_arns = {
            identity = "arn:aws:acm:us-east-1:533267218013:certificate/11111111-1111-1111-1111-111111111111"
            patient  = "arn:aws:acm:us-east-1:533267218013:certificate/22222222-2222-2222-2222-222222222222"
          }
          enable_execute_api = true
        }
      }
    })
  }

  expect_failures = [terraform_data.guardrails]
}

run "prepare_consultation_with_private_grpc_port" {
  command = plan

  variables {
    deployment = {
      databases               = true
      runtime                 = "fargate"
      consultation_enabled    = true
      consultation_deployable = true
      appointment_enabled     = true
      start_fargate           = false
      dns_suffix              = "alergoassist.internal"
      images = {
        identity = {
          repository = "alergoassist/identity-service"
          digest     = "sha256:1111111111111111111111111111111111111111111111111111111111111111"
        }
        patient = {
          repository = "alergoassist/patient-service"
          digest     = "sha256:2222222222222222222222222222222222222222222222222222222222222222"
        }
        appointment = {
          repository = "alergoassist/appointment-service"
          digest     = "sha256:3333333333333333333333333333333333333333333333333333333333333333"
        }
        consultation = {
          repository = "alergoassist/consultation-service"
          digest     = "sha256:4444444444444444444444444444444444444444444444444444444444444444"
        }
      }
      execution_role_arns = {
        identity     = "arn:aws:iam::533267218013:role/MockIdentityExecutionRole"
        patient      = "arn:aws:iam::533267218013:role/MockPatientExecutionRole"
        appointment  = "arn:aws:iam::533267218013:role/MockAppointmentExecutionRole"
        consultation = "arn:aws:iam::533267218013:role/MockConsultationExecutionRole"
      }
    }
  }

  assert {
    condition = alltrue([
      toset(local.services) == toset(["identity", "patient", "appointment", "consultation"]),
      toset(keys(local.ingress_ports)) == toset(["identity", "patient", "appointment", "consultation"]),
      local.ports.consultation == 8084,
      local.workloads.consultation.env.CONSULTATION_APPOINTMENT_ORIGIN == "https://appointment.qa.alergoassist.internal:8083",
      local.workloads.consultation.env.CONSULTATION_GRPC_PORT == "9094",
      local.workloads.consultation.env.CONSULTATION_GRPC_TLS_ENABLED == "true",
      local.workloads.consultation.secret_fields.GRPC_CERTIFICATE_PEM == "grpc_certificate_pem",
      local.workloads.consultation.secret_fields.GRPC_PRIVATE_KEY_PEM == "grpc_private_key_pem",
      local.workloads.consultation.secret_fields.APPOINTMENT_TLS_TRUSTSTORE_B64 == "appointment_tls_truststore_b64",
      local.workloads.appointment.secret_fields.PATIENT_TLS_TRUSTSTORE_B64 == "identity_tls_truststore_b64",
      local.workloads.appointment.secret_fields.PATIENT_TLS_TRUSTSTORE_PASSWORD == "identity_tls_truststore_password",
      local.workloads.consultation.envoy_image == "envoyproxy/envoy:v1.31.0",
      strcontains(local.workloads.consultation.envoy_config, "/grpc/consultation/"),
      strcontains(local.workloads.consultation.envoy_config, "/etc/envoy/consultation-ca.pem"),
      module.database[0].services.consultation.name == "consultation_db",
      length(aws_ecs_service.app) == 4,
      aws_ecs_service.app["consultation"].desired_count == 0,
      module.security.consultation_appointment_rules.ingress_count == 1,
      module.security.consultation_appointment_rules.egress_port == 8083,
    ])
    error_message = "Consultation must be prepared with an isolated logical database, private Appointment access, TLS gRPC port 9094 and zero running tasks."
  }
}

run "ignore_consultation_image_when_disabled" {
  command = plan

  variables {
    deployment = {
      databases            = true
      runtime              = "fargate"
      consultation_enabled = false
      start_fargate        = false
      dns_suffix           = "alergoassist.internal"
      images = {
        identity = {
          repository = "alergoassist/identity-service"
          digest     = "sha256:1111111111111111111111111111111111111111111111111111111111111111"
        }
        patient = {
          repository = "alergoassist/patient-service"
          digest     = "sha256:2222222222222222222222222222222222222222222222222222222222222222"
        }
        appointment = {
          repository = "alergoassist/appointment-service"
          digest     = "sha256:3333333333333333333333333333333333333333333333333333333333333333"
        }
        consultation = {
          repository = "alergoassist/consultation-service"
          digest     = "sha256:4444444444444444444444444444444444444444444444444444444444444444"
        }
      }
      execution_role_arns = {
        identity    = "arn:aws:iam::533267218013:role/MockIdentityExecutionRole"
        patient     = "arn:aws:iam::533267218013:role/MockPatientExecutionRole"
        appointment = "arn:aws:iam::533267218013:role/MockAppointmentExecutionRole"
      }
    }
  }

  assert {
    condition = alltrue([
      toset(local.services) == toset(["identity", "patient", "appointment"]),
      !contains(keys(local.images), "consultation"),
      length(aws_ecs_service.app) == 3,
      length(aws_ecs_service.app["appointment"].load_balancer) == 0,
    ])
    error_message = "A Consultation image must not activate the service when consultation_enabled is false."
  }
}

run "prepare_consultation_without_runtime_image" {
  command = plan

  variables {
    deployment = merge(var.deployment, {
      databases                   = true
      runtime                     = "none"
      qa_mode                     = "inactive"
      consultation_enabled        = true
      appointment_enabled         = true
      start_fargate               = false
      start_ec2                   = false
      private_endpoints           = false
      request_peering             = false
      route_peering               = false
      bastion_ip                  = null
      patient_identity_private_ca = false
      private_nlb_discovery       = false
      images                      = {}
      execution_role_arns         = {}
    })
  }

  assert {
    condition = alltrue([
      toset(local.services) == toset(["identity", "patient", "appointment", "consultation"]),
      length(module.database[0].instance_ids) == 1,
      module.database[0].logical_database_contract.consultation.database == "consultation_db",
      module.database[0].logical_database_contract.consultation.role == "consultation_app",
      contains(keys(module.security.app_security_group_ids), "consultation"),
      length(aws_secretsmanager_secret.application) == 4,
      length(aws_ecs_service.app) == 0,
    ])
    error_message = "Inactive QA Consultation preparation must create only the shared RDS logical contract, isolated security/secret metadata and no ECS workload."
  }
}

run "reject_consultation_without_valid_digest" {
  command = plan

  variables {
    deployment = {
      databases               = true
      runtime                 = "fargate"
      consultation_enabled    = true
      consultation_deployable = true
      appointment_enabled     = true
      start_fargate           = false
      dns_suffix              = "alergoassist.internal"
      images = {
        identity = {
          repository = "alergoassist/identity-service"
          digest     = "sha256:1111111111111111111111111111111111111111111111111111111111111111"
        }
        patient = {
          repository = "alergoassist/patient-service"
          digest     = "sha256:2222222222222222222222222222222222222222222222222222222222222222"
        }
        appointment = {
          repository = "alergoassist/appointment-service"
          digest     = "sha256:3333333333333333333333333333333333333333333333333333333333333333"
        }
        consultation = {
          repository = "alergoassist/consultation-service"
          digest     = "not-a-digest"
        }
      }
      execution_role_arns = {
        identity     = "arn:aws:iam::533267218013:role/MockIdentityExecutionRole"
        patient      = "arn:aws:iam::533267218013:role/MockPatientExecutionRole"
        appointment  = "arn:aws:iam::533267218013:role/MockAppointmentExecutionRole"
        consultation = "arn:aws:iam::533267218013:role/MockConsultationExecutionRole"
      }
    }
  }

  expect_failures = [terraform_data.guardrails]
}

run "qa_inactive_forces_zero_capacity_and_retains_database" {
  command = plan

  variables {
    deployment = merge(var.deployment, {
      qa_mode       = "inactive"
      start_fargate = true
    })
  }

  assert {
    condition = (
      alltrue([for service in aws_ecs_service.app : service.desired_count == 0]) &&
      alltrue([for target in aws_appautoscaling_target.app : target.min_capacity == 0 && target.max_capacity == 0]) &&
      length(module.database[0].instance_ids) == 1
    )
    error_message = "QA inactive mode must suspend task capacity and retain the database resource."
  }
}

run "qa_inactive_removes_alb_but_retains_database" {
  command = plan

  variables {
    deployment = merge(var.deployment, {
      qa_mode       = "inactive"
      start_fargate = true
      load_balancer = {
        certificate_arn = "arn:aws:acm:us-east-1:533267218013:certificate/00000000-0000-0000-0000-000000000000"
        tls_server_name = "example.invalid"
      }
    })
  }

  assert {
    condition     = length(module.load_balancer.resources.alb) == 0 && length(module.database[0].instance_ids) == 1
    error_message = "QA inactive must remove ALB cost while retaining the database resource."
  }
}

run "reject_inactive_prod_mode" {
  command = plan

  variables {
    name = "prod"
    deployment = merge(var.deployment, {
      qa_mode = "inactive"
    })
  }

  expect_failures = [terraform_data.guardrails]
}
