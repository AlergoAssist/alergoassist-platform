mock_provider "aws" {
  mock_resource "aws_ecs_task_definition" {
    defaults = { arn = "arn:aws:ecs:us-east-1:533267218013:task-definition/mock:1" }
  }

  mock_resource "aws_cloudwatch_log_group" {
    defaults = { arn = "arn:aws:logs:us-east-1:533267218013:log-group:/alergoassist/qa/mock" }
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

variables {
  name       = "qa"
  account_id = "533267218013"
  cidr       = "10.10.0.0/16"
  deployment = {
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
      aws_apigatewayv2_api.app[0].disable_execute_api_endpoint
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
