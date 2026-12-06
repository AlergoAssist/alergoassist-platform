mock_provider "aws" {
  mock_resource "aws_lb" {
    defaults = { arn = "arn:aws:elasticloadbalancing:us-east-1:767398101419:loadbalancer/app/mock/0000000000000001" }
  }

  mock_resource "aws_lb_listener" {
    defaults = { arn = "arn:aws:elasticloadbalancing:us-east-1:767398101419:listener/app/mock/0000000000000001/0000000000000002" }
  }

  mock_resource "aws_lb_target_group" {
    defaults = { arn = "arn:aws:elasticloadbalancing:us-east-1:767398101419:targetgroup/mock/0000000000000001" }
  }

  mock_resource "aws_ecs_task_definition" {
    defaults = { arn = "arn:aws:ecs:us-east-1:767398101419:task-definition/mock:1" }
  }

  mock_resource "aws_service_discovery_service" {
    defaults = { arn = "arn:aws:servicediscovery:us-east-1:767398101419:service/srv-mock" }
  }

  mock_resource "aws_cloudwatch_log_group" {
    defaults = { arn = "arn:aws:logs:us-east-1:767398101419:log-group:/alergoassist/prod/mock" }
  }

  mock_resource "aws_db_instance" {
    defaults = {
      master_user_secret = [{
        secret_arn    = "arn:aws:secretsmanager:us-east-1:767398101419:secret:mock-rds-admin"
        secret_status = "active"
      }]
    }
  }
}

mock_provider "aws" {
  alias = "plan"

  override_resource {
    target          = aws_subnet.app["0"]
    override_during = plan
    values          = { id = "subnet-00000000000000001" }
  }

  override_resource {
    target          = aws_subnet.app["1"]
    override_during = plan
    values          = { id = "subnet-00000000000000002" }
  }

  override_resource {
    target          = aws_security_group.app["identity"]
    override_during = plan
    values          = { id = "sg-00000000000000001" }
  }

  override_resource {
    target          = aws_security_group.app["patient"]
    override_during = plan
    values          = { id = "sg-00000000000000002" }
  }

  override_resource {
    target          = aws_security_group.alb[0]
    override_during = plan
    values          = { id = "sg-00000000000000003" }
  }

  override_resource {
    target          = aws_security_group.vpc_link[0]
    override_during = plan
    values          = { id = "sg-00000000000000004" }
  }

  override_resource {
    target          = aws_lb_target_group.app["identity"]
    override_during = plan
    values          = { arn = "arn:aws:elasticloadbalancing:us-east-1:767398101419:targetgroup/mock-identity/0000000000000001" }
  }

  override_resource {
    target          = aws_lb_target_group.app["patient"]
    override_during = plan
    values          = { arn = "arn:aws:elasticloadbalancing:us-east-1:767398101419:targetgroup/mock-patient/0000000000000002" }
  }

  override_resource {
    target          = aws_lb_listener.https[0]
    override_during = plan
    values          = { arn = "arn:aws:elasticloadbalancing:us-east-1:767398101419:listener/app/mock/0000000000000001/0000000000000002" }
  }

  override_resource {
    target          = aws_apigatewayv2_vpc_link.app[0]
    override_during = plan
    values          = { id = "mocklink" }
  }
}

# These are synthetic settings. Only the mock provider is used, including when seeding test state.
variables {
  name       = "prod"
  account_id = "767398101419"
  cidr       = "10.20.0.0/16"
  deployment = {
    databases         = true
    database_multi_az = true
    runtime           = "fargate"
    private_endpoints = true
    endpoint_az_count = 2
    start_fargate     = true
    dns_suffix        = "example.invalid"
    execution_role_arns = {
      identity = "arn:aws:iam::767398101419:role/MockIdentityExecutionRole"
      patient  = "arn:aws:iam::767398101419:role/MockPatientExecutionRole"
    }
    load_balancer = {
      certificate_arn = "arn:aws:acm:us-east-1:767398101419:certificate/00000000-0000-0000-0000-000000000000"
      tls_server_name = "example.invalid"
    }
    http_api = {}
  }
}

run "cold_idle" {
  command = plan
  variables {
    deployment = {}
  }

  assert {
    condition = alltrue([
      length(aws_vpc_endpoint.interface) == 0, length(aws_vpc_endpoint.s3) == 0,
      length(module.database) == 0, length(aws_ecs_service.app) == 0,
      length(aws_appautoscaling_target.app) == 0, length(aws_appautoscaling_policy.app) == 0,
      length(aws_lb.app) == 0, length(aws_apigatewayv2_api.app) == 0,
      length(aws_apigatewayv2_vpc_link.app) == 0, length(aws_cloudwatch_log_group.http_api) == 0,
      length(aws_instance.app) == 0,
    ])
    error_message = "Default idle must create no workload, database, ingress or endpoint resources."
  }
}

run "prepared_idle" {
  command = plan
  variables {
    deployment = merge(var.deployment, {
      start_fargate     = false
      private_endpoints = false
      load_balancer     = null
      http_api          = null
    })
  }

  assert {
    condition = alltrue([
      length(aws_ecs_service.app) == 2,
      alltrue([for svc in aws_ecs_service.app : svc.desired_count == 0]),
      alltrue([for target in aws_appautoscaling_target.app : target.min_capacity == 0 && target.max_capacity == 0]),
      length(aws_appautoscaling_policy.app) == 0,
      length(aws_vpc_endpoint.interface) == 0,
      length(aws_vpc_endpoint.s3) == 1,
    ])
    error_message = "A prepared environment must create the two services at zero and keep paid network resources disabled."
  }
}

run "qa_prepared_with_private_ca" {
  command = plan

  variables {
    name       = "qa"
    account_id = "533267218013"
    cidr       = "10.10.0.0/16"
    deployment = {
      databases                   = true
      runtime                     = "fargate"
      dns_suffix                  = "alergoassist.internal"
      patient_identity_private_ca = true
      prepare_http_api_endpoint   = true
      execution_role_arns = {
        identity = "arn:aws:iam::533267218013:role/MockIdentityExecutionRole"
        patient  = "arn:aws:iam::533267218013:role/MockPatientExecutionRole"
      }
    }
  }

  assert {
    condition = (
      local.namespace == "qa.alergoassist.internal" &&
      local.workloads["patient"].env.PATIENT_IDENTITY_BASE_URL == "https://identity.qa.alergoassist.internal:8081" &&
      local.workloads["patient"].secret_fields.PATIENT_TLS_TRUSTSTORE_B64 == "identity_tls_truststore_b64" &&
      !contains(keys(local.workloads["identity"].secret_fields), "PATIENT_TLS_TRUSTSTORE_B64") &&
      !contains(keys(local.workloads["patient"].secret_fields), "JWT_PRIVATE_PEM") &&
      strcontains(local.workloads["patient"].command[0], "-Djavax.net.ssl.trustStore=") &&
      !strcontains(local.workloads["identity"].command[0], "-Djavax.net.ssl.trustStore=") &&
      length(aws_ecs_service.app) == 2 &&
      alltrue([for svc in aws_ecs_service.app : svc.desired_count == 0]) &&
      length(aws_vpc_endpoint.interface) == 0 &&
      length(aws_lb.app) == 0 &&
      length(aws_apigatewayv2_api.app) == 1 &&
      aws_apigatewayv2_api.app[0].disable_execute_api_endpoint &&
      length(aws_apigatewayv2_vpc_link.app) == 0 &&
      length(aws_apigatewayv2_integration.alb) == 0 &&
      length(aws_apigatewayv2_route.app) == 0 &&
      length(aws_apigatewayv2_stage.app) == 0 &&
      length(aws_cloudwatch_log_group.http_api) == 0 &&
      alltrue([for task in aws_ecs_task_definition.app : task.task_role_arn == null])
    )
    error_message = "QA must keep the two services at zero without task roles or ingress while preparing the disabled API and Patient trust."
  }
}

run "qa_private_nlb_discovery" {
  command = plan
  providers = {
    aws = aws.plan
  }

  variables {
    name       = "qa"
    account_id = "533267218013"
    cidr       = "10.10.0.0/16"
    deployment = {
      databases                   = true
      runtime                     = "fargate"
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

  assert {
    condition = (
      length(aws_service_discovery_private_dns_namespace.app) == 0 &&
      length(aws_service_discovery_service.app) == 0 &&
      aws_lb.discovery[0].internal &&
      aws_lb.discovery[0].load_balancer_type == "network" &&
      aws_route53_zone.discovery[0].name == "qa.alergoassist.internal" &&
      toset([for record in aws_route53_record.discovery : record.name]) ==
      toset(["identity.qa.alergoassist.internal", "patient.qa.alergoassist.internal"])
    )
    error_message = "QA discovery must use the private NLB and the application DNS names without Cloud Map."
  }

  assert {
    condition = (
      length(aws_ecs_service.app) == 2 &&
      alltrue([for name, svc in aws_ecs_service.app :
        svc.desired_count == 0 && !svc.network_configuration[0].assign_public_ip &&
        length(svc.service_registries) == 0 && length(svc.load_balancer) == 1 &&
        one(svc.load_balancer).container_port == local.ports[name] &&
        aws_lb_listener.discovery[name].protocol == "TCP" &&
        aws_lb_target_group.discovery[name].protocol == "TCP" &&
        aws_lb_target_group.discovery[name].target_type == "ip" &&
        aws_lb_target_group.discovery[name].health_check[0].protocol == "TCP"
      ]) &&
      local.workloads["patient"].env.PATIENT_IDENTITY_BASE_URL == "https://identity.qa.alergoassist.internal:8081" &&
      aws_apigatewayv2_api.app[0].disable_execute_api_endpoint &&
      length(aws_lb.app) == 0 && length(aws_apigatewayv2_vpc_link.app) == 0 &&
      length(aws_apigatewayv2_route.app) == 0 && length(aws_apigatewayv2_stage.app) == 0 &&
      length(aws_vpc_endpoint.interface) == 0
    )
    error_message = "The NLB must pass application TLS through to private Fargate targets while public ingress and tasks stay off."
  }
}

run "qa_api_endpoint_only" {
  command = plan

  override_resource {
    target          = aws_apigatewayv2_api.app[0]
    override_during = plan
    values          = { api_endpoint = "synthetic-api-endpoint" }
  }

  variables {
    name       = "qa"
    account_id = "533267218013"
    cidr       = "10.10.0.0/16"
    deployment = {
      prepare_http_api_endpoint = true
    }
  }

  assert {
    condition = (
      length(aws_apigatewayv2_api.app) == 1 &&
      aws_apigatewayv2_api.app[0].disable_execute_api_endpoint &&
      output.api_gateway_endpoint == "synthetic-api-endpoint" &&
      length(aws_apigatewayv2_stage.app) == 0 &&
      length(aws_apigatewayv2_route.app) == 0 &&
      length(aws_apigatewayv2_integration.alb) == 0 &&
      length(aws_apigatewayv2_vpc_link.app) == 0 &&
      length(aws_ecs_service.app) == 0 &&
      length(aws_lb.app) == 0
    )
    error_message = "QA endpoint preparation must create a disabled API without runtime roles or any application ingress."
  }
}

run "qa_operational" {
  command   = plan
  providers = { aws = aws.plan }
  variables {
    name       = "qa"
    account_id = "533267218013"
    cidr       = "10.10.0.0/16"
    deployment = {
      databases         = true
      runtime           = "fargate"
      private_endpoints = true
      start_fargate     = true
      dns_suffix        = "example.invalid"
      execution_role_arns = {
        identity = "arn:aws:iam::533267218013:role/MockIdentityExecutionRole"
        patient  = "arn:aws:iam::533267218013:role/MockPatientExecutionRole"
      }
      fargate_scaling = {
        max_capacity  = 4
        cpu_target    = 55
        memory_target = 75
      }
      load_balancer = {
        certificate_arn = "arn:aws:acm:us-east-1:533267218013:certificate/00000000-0000-0000-0000-000000000000"
        tls_server_name = "example.invalid"
      }
    }
  }

  assert {
    condition = alltrue([
      length(module.database[0].instance_ids) == 1,
      length(aws_ecs_service.app) == 2,
      alltrue([for svc in aws_ecs_service.app : svc.desired_count == 1]),
      alltrue([for endpoint in aws_vpc_endpoint.interface : length(endpoint.subnet_ids) == 1]),
      alltrue([for target in aws_appautoscaling_target.app : target.min_capacity == 1 && target.max_capacity == 4]),
      toset([for policy in aws_appautoscaling_policy.app : policy.target_tracking_scaling_policy_configuration[0].target_value]) == toset([55, 75]),
      length(aws_lb.app[0].subnets) == 2,
      length(aws_apigatewayv2_vpc_link.app) == 0,
      length(aws_vpc_security_group_ingress_rule.alb_from_vpc_link) == 0,
    ])
    error_message = "QA must start one task per service and support ALB preparation without API ingress."
  }
}

run "prod_ha" {
  command   = plan
  providers = { aws = aws.plan }

  assert {
    condition = alltrue([
      length(module.database[0].instance_ids) == 2,
      length(aws_vpc_endpoint.interface) == 4,
      alltrue([for endpoint in aws_vpc_endpoint.interface : length(endpoint.subnet_ids) == 2]),
      length(aws_ecs_service.app) == 2,
      alltrue([for svc in aws_ecs_service.app : svc.desired_count == 2 && length(svc.network_configuration[0].subnets) == 2 &&
        !svc.network_configuration[0].assign_public_ip && svc.availability_zone_rebalancing == "ENABLED" &&
        svc.deployment_minimum_healthy_percent == 100 && svc.deployment_maximum_percent == 200 &&
      svc.deployment_circuit_breaker[0].enable && svc.deployment_circuit_breaker[0].rollback]),
      alltrue([for target in aws_appautoscaling_target.app : target.min_capacity == 2 && target.max_capacity == 3 &&
      !target.suspended_state[0].dynamic_scaling_out_suspended && target.suspended_state[0].scheduled_scaling_suspended]),
      length(aws_appautoscaling_policy.app) == 4,
    ])
    error_message = "PROD must plan two private replicas per service over two AZs with scaling and rolling rollback."
  }

  assert {
    condition = alltrue([
      aws_lb.app[0].internal, length(aws_lb.app[0].subnets) == 2,
      aws_lb_listener.https[0].default_action[0].fixed_response[0].status_code == "404",
      toset(keys(aws_lb_target_group.app)) == toset(["identity", "patient"]),
      alltrue([for service, group in aws_lb_target_group.app : group.protocol == "HTTPS" && group.target_type == "ip" &&
        group.health_check[0].protocol == "HTTPS" && group.health_check[0].matcher == "401" &&
        !startswith(group.health_check[0].path, "/actuator") &&
        one(aws_ecs_service.app[service].load_balancer).target_group_arn == group.arn &&
        aws_vpc_security_group_ingress_rule.app_from_alb[service].from_port == group.port &&
        aws_vpc_security_group_ingress_rule.app_from_alb[service].referenced_security_group_id == aws_security_group.alb[0].id &&
      aws_vpc_security_group_egress_rule.alb_to_app[service].referenced_security_group_id == aws_security_group.app[service].id]),
      aws_vpc_security_group_ingress_rule.alb_from_vpc_link[0].referenced_security_group_id == aws_security_group.vpc_link[0].id,
      aws_vpc_security_group_ingress_rule.alb_from_vpc_link[0].from_port == 443,
      aws_vpc_security_group_ingress_rule.alb_from_vpc_link[0].cidr_ipv4 == null,
      aws_vpc_security_group_ingress_rule.identity_from_patient.referenced_security_group_id == aws_security_group.app["patient"].id,
      length(aws_lb_listener_rule.api) == 20,
      alltrue(flatten([for rule in aws_lb_listener_rule.api : [
        for condition in rule.condition : [
          for path in condition.path_pattern : alltrue([
            for pattern in path.regex_values : startswith(pattern, "^/api/v1/") && endswith(pattern, "$") && !strcontains(pattern, ".*")
          ])
        ]
      ]])),
    ])
    error_message = "Traffic must use only the VPC-link and ALB security groups on the intended ports, preserving direct Patient-to-Identity HTTPS."
  }

  assert {
    condition = alltrue([
      aws_apigatewayv2_api.app[0].disable_execute_api_endpoint,
      aws_apigatewayv2_integration.alb[0].integration_uri == aws_lb_listener.https[0].arn,
      aws_apigatewayv2_integration.alb[0].connection_type == "VPC_LINK",
      aws_apigatewayv2_integration.alb[0].connection_id == aws_apigatewayv2_vpc_link.app[0].id,
      aws_apigatewayv2_integration.alb[0].tls_config[0].server_name_to_verify == "example.invalid",
      length(aws_apigatewayv2_integration.alb[0].request_parameters) == 1,
      aws_apigatewayv2_integration.alb[0].request_parameters["overwrite:path"] == "$request.path",
      alltrue([for route in aws_apigatewayv2_route.app : can(regex("^(GET|POST|PUT|PATCH|OPTIONS) /api/v1/(auth|users|roles|permissions|patients)(/[^*+]+)?$", route.route_key))]),
      aws_apigatewayv2_route.app["POST /api/v1/auth/login"].authorization_type == "NONE",
      aws_apigatewayv2_route.app["POST /api/v1/auth/refresh"].authorization_type == "NONE",
      contains(keys(aws_apigatewayv2_route.app), "PUT /api/v1/patients/{id}/assignment"),
      length(aws_apigatewayv2_route.app) == 44,
      aws_apigatewayv2_stage.app[0].default_route_settings[0].throttling_rate_limit == 25,
      aws_apigatewayv2_stage.app[0].default_route_settings[0].throttling_burst_limit == 50,
    ])
    error_message = "Only explicitly permitted routes should reach the TLS-verified private integration, without adding the stage prefix or rewriting headers."
  }
}

run "seed_prod_state" {
  command = apply
}

run "retain_prod_at_zero" {
  command = plan
  variables {
    deployment = merge(var.deployment, {
      start_fargate = false
      http_api      = null
    })
  }

  assert {
    condition = alltrue([
      length(aws_appautoscaling_policy.app) == 0,
      alltrue([for svc in aws_ecs_service.app : svc.desired_count == 2]),
      alltrue([for target in aws_appautoscaling_target.app : target.min_capacity == 0 && target.max_capacity == 0 &&
        target.suspended_state[0].dynamic_scaling_in_suspended && target.suspended_state[0].dynamic_scaling_out_suspended &&
      target.suspended_state[0].scheduled_scaling_suspended]),
      length(aws_apigatewayv2_api.app) == 0,
      length(aws_lb.app) == 1,
      length(module.database[0].instance_ids) == 2,
    ])
    error_message = "A shutdown plan must hand capacity to the zero-bounded suspended target without resetting ECS desired count or removing the databases."
  }
}

run "remove_prod_idle_costs" {
  command = plan
  variables {
    deployment = merge(var.deployment, {
      start_fargate     = false
      private_endpoints = false
      http_api          = null
      load_balancer     = null
    })
  }

  assert {
    condition = alltrue([
      length(aws_lb.app) == 0, length(aws_lb_target_group.app) == 0,
      length(aws_apigatewayv2_vpc_link.app) == 0, length(aws_vpc_endpoint.interface) == 0,
      length(aws_vpc_endpoint.s3) == 1, length(aws_ecs_service.app) == 2,
      length(module.database[0].instance_ids) == 2,
    ])
    error_message = "Removing hourly ingress and endpoint resources must retain RDS, ECS and the S3 gateway."
  }
}

run "reject_gateway_without_alb" {
  command = plan
  variables {
    deployment = { http_api = {} }
  }
  expect_failures = [terraform_data.guardrails]
}

run "reject_unsupported_link_zone" {
  command = plan
  variables {
    deployment = merge(var.deployment, { az_ids = ["use1-az1", "use1-az3"] })
  }
  expect_failures = [terraform_data.guardrails]
}

run "reject_active_prod_in_one_az" {
  command = plan
  variables {
    deployment = merge(var.deployment, { endpoint_az_count = 1 })
  }
  expect_failures = [terraform_data.guardrails]
}

run "reject_active_without_endpoints" {
  command = plan
  variables {
    deployment = merge(var.deployment, { private_endpoints = false })
  }
  expect_failures = [terraform_data.guardrails]
}
