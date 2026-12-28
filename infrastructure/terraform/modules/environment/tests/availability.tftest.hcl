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
    target          = module.network.aws_subnet.app["0"]
    override_during = plan
    values          = { id = "subnet-00000000000000001" }
  }

  override_resource {
    target          = module.network.aws_subnet.app["1"]
    override_during = plan
    values          = { id = "subnet-00000000000000002" }
  }

  override_resource {
    target          = module.security.aws_security_group.app["identity"]
    override_during = plan
    values          = { id = "sg-00000000000000001" }
  }

  override_resource {
    target          = module.security.aws_security_group.app["patient"]
    override_during = plan
    values          = { id = "sg-00000000000000002" }
  }

  override_resource {
    target          = module.load_balancer.aws_security_group.alb[0]
    override_during = plan
    values          = { id = "sg-00000000000000003" }
  }

  override_resource {
    target          = module.api_gateway.aws_security_group.vpc_link[0]
    override_during = plan
    values          = { id = "sg-00000000000000004" }
  }

  override_resource {
    target          = aws_security_group.discovery[0]
    override_during = plan
    values          = { id = "sg-00000000000000005" }
  }

  override_resource {
    target          = module.load_balancer.aws_lb_target_group.app["identity"]
    override_during = plan
    values          = { arn = "arn:aws:elasticloadbalancing:us-east-1:767398101419:targetgroup/mock-identity/0000000000000001" }
  }

  override_resource {
    target          = module.load_balancer.aws_lb_target_group.app["patient"]
    override_during = plan
    values          = { arn = "arn:aws:elasticloadbalancing:us-east-1:767398101419:targetgroup/mock-patient/0000000000000002" }
  }

  override_resource {
    target          = module.load_balancer.aws_lb_listener.https[0]
    override_during = plan
    values          = { arn = "arn:aws:elasticloadbalancing:us-east-1:767398101419:listener/app/mock/0000000000000001/0000000000000002" }
  }

  override_resource {
    target          = module.api_gateway.aws_apigatewayv2_vpc_link.app[0]
    override_during = plan
    values          = { id = "mocklink" }
  }

  override_resource {
    target          = aws_lb_listener.discovery["identity"]
    override_during = plan
    values          = { arn = "arn:aws:elasticloadbalancing:us-east-1:533267218013:listener/net/mock/0000000000000001/0000000000000002" }
  }

  override_resource {
    target          = aws_lb_listener.discovery["patient"]
    override_during = plan
    values          = { arn = "arn:aws:elasticloadbalancing:us-east-1:533267218013:listener/net/mock/0000000000000001/0000000000000003" }
  }

  override_resource {
    target          = module.api_gateway.aws_apigatewayv2_integration.nlb["identity"]
    override_during = plan
    values          = { id = "identity-mock" }
  }

  override_resource {
    target          = module.api_gateway.aws_apigatewayv2_integration.nlb["patient"]
    override_during = plan
    values          = { id = "patient-mock" }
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
      length(module.load_balancer.resources.alb) == 0, length(module.api_gateway.resources.api) == 0,
      length(module.api_gateway.resources.vpc_link) == 0, length(module.api_gateway.resources.http_api_log_group) == 0,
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
      toset(keys(local.ingress_ports)) == toset(["identity", "patient"]),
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
      local.workloads["patient"].secret_fields.PATIENT_TLS_TRUSTSTORE_PASSWORD == "identity_tls_truststore_password" &&
      !contains(keys(local.workloads["identity"].secret_fields), "PATIENT_TLS_TRUSTSTORE_B64") &&
      !contains(keys(local.workloads["patient"].secret_fields), "JWT_PRIVATE_PEM") &&
      strcontains(local.workloads["patient"].command[0], "-Djavax.net.ssl.trustStore=") &&
      strcontains(local.workloads["patient"].command[0], "-Djavax.net.ssl.trustStorePassword=") &&
      !strcontains(local.workloads["identity"].command[0], "-Djavax.net.ssl.trustStore=") &&
      !strcontains(local.workloads["identity"].command[0], "\r") &&
      !strcontains(local.workloads["patient"].command[0], "\r") &&
      length(aws_ecs_service.app) == 2 &&
      alltrue([for svc in aws_ecs_service.app : svc.desired_count == 0]) &&
      length(aws_vpc_endpoint.interface) == 0 &&
      length(module.load_balancer.resources.alb) == 0 &&
      length(module.api_gateway.resources.api) == 1 &&
      module.api_gateway.resources.api[0].disable_execute_api_endpoint &&
      length(module.api_gateway.resources.vpc_link) == 0 &&
      length(module.api_gateway.resources.alb_integrations) == 0 &&
      length(module.api_gateway.resources.routes) == 0 &&
      length(module.api_gateway.resources.stage) == 0 &&
      length(module.api_gateway.resources.http_api_log_group) == 0 &&
      alltrue([for task in aws_ecs_task_definition.app : task.task_role_arn == null])
    )
    error_message = "QA startup scripts must use LF while keeping the services at zero without task roles or ingress."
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
      cors_allowed_origins        = ["https://qa.example.test"]
      http_api = {
        nlb_tls_server_names = {
          identity = "identity-origin.example.com"
          patient  = "patient-origin.example.com"
        }
      }
      custom_domain = {
        domain_name        = "api.example.com"
        certificate_arn    = "arn:aws:acm:us-east-1:533267218013:certificate/00000000-0000-0000-0000-000000000000"
        truststore_uri     = "s3://qa-mock-releases/ingress/cloudflare-ca.pem"
        truststore_version = "mock-version"
      }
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
      local.workloads["identity"].env.IDENTITY_ALLOWED_ORIGINS == "https://qa.example.test" &&
      local.workloads["patient"].env.PATIENT_ALLOWED_ORIGINS == "https://qa.example.test" &&
      module.api_gateway.resources.api[0].disable_execute_api_endpoint &&
      length(module.load_balancer.resources.alb) == 0 &&
      length(module.api_gateway.resources.vpc_link) == 1 &&
      module.api_gateway.resources.vpc_link[0].subnet_ids == aws_lb.discovery[0].subnets &&
      length(module.api_gateway.resources.nlb_integrations) == 2 &&
      length(module.api_gateway.resources.alb_integrations) == 0 &&
      length(module.api_gateway.resources.routes) == 44 &&
      length(module.api_gateway.resources.stage) == 1 &&
      module.api_gateway.resources.stage[0].default_route_settings[0].throttling_rate_limit == 25 &&
      module.api_gateway.resources.stage[0].default_route_settings[0].throttling_burst_limit == 50 &&
      length(aws_vpc_endpoint.interface) == 0
    )
    error_message = "The NLB must pass TLS through to private Fargate targets, with the link in the NLB subnets and no additional load balancer."
  }

  assert {
    condition = alltrue([for name, integration in module.api_gateway.resources.nlb_integrations :
      integration.integration_uri == aws_lb_listener.discovery[name].arn &&
      integration.connection_id == module.api_gateway.resources.vpc_link[0].id &&
      integration.tls_config[0].server_name_to_verify == "${name}-origin.example.com" &&
      integration.request_parameters["overwrite:path"] == "$request.path" &&
      integration.request_parameters["overwrite:header.Host"] == integration.tls_config[0].server_name_to_verify &&
      local.workloads[name].env.GATEWAY_TLS_SERVER_NAME == "${name}-origin.example.com" &&
      local.workloads[name].secret_fields.GATEWAY_KEYSTORE_B64 == "gateway_keystore_b64" &&
      local.workloads[name].secret_fields.GATEWAY_KEYSTORE_PASSWORD == "gateway_keystore_password" &&
      strcontains(local.workloads[name].command[0], "server.ssl.server-name-bundles[0].server-name") &&
      module.api_gateway.resources.nlb_ingress_rules[name].referenced_security_group_id == module.api_gateway.resources.security_group[0].id &&
      module.api_gateway.resources.nlb_ingress_rules[name].from_port == local.ports[name] &&
      module.api_gateway.resources.nlb_ingress_rules[name].to_port == local.ports[name] &&
      module.api_gateway.resources.nlb_egress_rules[name].referenced_security_group_id == aws_security_group.discovery[0].id
    ])
    error_message = "QA integrations require distinct verified SNI names, matching ECS bundles and narrowly scoped security group rules."
  }

  assert {
    condition = (
      alltrue([for key, route in module.api_gateway.resources.routes :
        can(regex("^(GET|POST|PUT|PATCH|OPTIONS) /api/v1/(auth|users|roles|permissions|patients)(/[^*+]+)?$", key)) &&
        route.target == (strcontains(key, " /api/v1/patients") ? "integrations/patient-mock" : "integrations/identity-mock")
      ]) &&
      toset([for settings in module.api_gateway.resources.stage[0].route_settings :
        settings.route_key if settings.throttling_rate_limit == 5 && settings.throttling_burst_limit == 10
      ]) == toset(["POST /api/v1/auth/login", "POST /api/v1/auth/refresh"]) &&
      module.api_gateway.resources.domain[0].domain_name == "api.example.com" &&
      module.api_gateway.resources.domain[0].domain_name_configuration[0].security_policy == "TLS_1_2" &&
      module.api_gateway.resources.domain[0].mutual_tls_authentication[0].truststore_uri == "s3://qa-mock-releases/ingress/cloudflare-ca.pem" &&
      module.api_gateway.resources.domain[0].mutual_tls_authentication[0].truststore_version == "mock-version" &&
      length(module.api_gateway.resources.api_mapping) == 1 &&
      module.api_gateway.resources.api_mapping[0].api_mapping_key == null
    )
    error_message = "The QA mapping must require the dedicated truststore, route only the allowlist, and separately throttle login and refresh."
  }
}

run "reject_qa_private_ca_for_gateway_tls" {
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
      private_nlb_discovery       = true
      http_api = {
        nlb_tls_server_names = {
          identity = "identity.qa.alergoassist.internal"
          patient  = "patient.qa.alergoassist.internal"
        }
      }
      execution_role_arns = {
        identity = "arn:aws:iam::533267218013:role/MockIdentityExecutionRole"
        patient  = "arn:aws:iam::533267218013:role/MockPatientExecutionRole"
      }
    }
  }

  expect_failures = [terraform_data.guardrails]
}

run "qa_api_endpoint_only" {
  command = plan

  override_resource {
    target          = module.api_gateway.aws_apigatewayv2_api.app[0]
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
      length(module.api_gateway.resources.api) == 1 &&
      module.api_gateway.resources.api[0].disable_execute_api_endpoint &&
      output.api_gateway_endpoint == "synthetic-api-endpoint" &&
      length(module.api_gateway.resources.stage) == 0 &&
      length(module.api_gateway.resources.routes) == 0 &&
      length(module.api_gateway.resources.alb_integrations) == 0 &&
      length(module.api_gateway.resources.vpc_link) == 0 &&
      length(aws_ecs_service.app) == 0 &&
      length(module.load_balancer.resources.alb) == 0
    )
    error_message = "QA endpoint preparation must create a disabled API without runtime roles or any application ingress."
  }
}

run "qa_academic_http_api" {
  command   = plan
  providers = { aws = aws.plan }

  override_resource {
    target          = module.api_gateway.aws_apigatewayv2_api.app[0]
    override_during = plan
    values          = { api_endpoint = "https://qa.execute-api.us-east-1.amazonaws.com" }
  }

  override_resource {
    target          = module.load_balancer.aws_lb_listener.qa_pages[0]
    override_during = plan
    values = {
      arn = "arn:aws:elasticloadbalancing:us-east-1:533267218013:listener/app/mock-academic/0000000000000001/0000000000000002"
    }
  }

  variables {
    name       = "qa"
    account_id = "533267218013"
    cidr       = "10.10.0.0/16"
    deployment = {
      databases            = true
      runtime              = "ec2"
      qa_mode              = "active"
      start_ec2            = false
      private_endpoints    = false
      dns_suffix           = "alergoassist.internal"
      cors_allowed_origins = []
      appointment_enabled  = true
      ec2 = {
        ami_id       = "ami-0123456789abcdef0"
        min_size     = 0
        desired_size = 0
        max_size     = 0
      }
      load_balancer = {
        academic_http_api = true
        internal_alb_discovery = {
          certificate_arns = {
            identity    = "arn:aws:acm:us-east-1:533267218013:certificate/00000000-0000-0000-0000-000000000001"
            patient     = "arn:aws:acm:us-east-1:533267218013:certificate/00000000-0000-0000-0000-000000000001"
            appointment = "arn:aws:acm:us-east-1:533267218013:certificate/00000000-0000-0000-0000-000000000001"
          }
        }
      }
      http_api = {}
      execution_role_arns = {
        identity    = "arn:aws:iam::533267218013:role/MockIdentityExecutionRole"
        patient     = "arn:aws:iam::533267218013:role/MockPatientExecutionRole"
        appointment = "arn:aws:iam::533267218013:role/MockAppointmentExecutionRole"
      }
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
      }
    }
  }

  assert {
    condition = alltrue([
      local.academic_http_api,
      !local.qa_pages,
      !module.api_gateway.resources.api[0].disable_execute_api_endpoint,
      output.api_gateway_endpoint == "https://qa.execute-api.us-east-1.amazonaws.com",
      length(module.api_gateway.resources.vpc_link) == 1,
      length(module.api_gateway.resources.alb_integrations) == 1,
      module.api_gateway.resources.alb_integrations[0].connection_type == "VPC_LINK",
      module.api_gateway.resources.alb_integrations[0].connection_id == module.api_gateway.resources.vpc_link[0].id,
      module.api_gateway.resources.alb_integrations[0].integration_uri == module.load_balancer.resources.qa_pages_listener[0].arn,
      length(module.load_balancer.resources.listener_rules) == length(local.api_paths),
      alltrue([for rule in module.load_balancer.resources.listener_rules : rule.listener_arn == module.load_balancer.resources.qa_pages_listener[0].arn])
    ])
    error_message = "The academic API must expose the generated HTTPS endpoint through a VPC Link to the QA ALB listener."
  }

  assert {
    condition = alltrue([
      module.api_gateway.resources.alb_ingress_rules[0].from_port == 80,
      module.api_gateway.resources.alb_ingress_rules[0].to_port == 80,
      module.api_gateway.resources.alb_ingress_rules[0].referenced_security_group_id == module.api_gateway.resources.security_group[0].id,
      length(module.load_balancer.resources.qa_pages_listener) == 1,
      module.load_balancer.resources.qa_pages_listener[0].port == 80,
      module.load_balancer.resources.qa_pages_listener[0].protocol == "HTTP",
      length(module.load_balancer.resources.https_listener) == 0,
      toset(keys(module.load_balancer.resources.internal_discovery_listeners)) == toset(["identity", "patient", "appointment"]),
      alltrue([for listener in values(module.load_balancer.resources.internal_discovery_listeners) : listener.protocol == "HTTPS"])
    ])
    error_message = "The academic profile must restrict the HTTP listener to the VPC Link and must not replace the internal HTTPS service contract with an ALB HTTPS listener."
  }

  assert {
    condition     = alltrue([for group in module.load_balancer.resources.target_groups : group.protocol == "HTTPS"])
    error_message = "The academic profile must retain HTTPS target groups."
  }

  assert {
    condition     = local.cors_origins == tolist([local.academic_web_origin])
    error_message = "The academic profile must use only the S3 Website origin for CORS."
  }

  assert {
    condition = alltrue([
      local.workloads["identity"].env.IDENTITY_ALLOWED_ORIGINS == local.academic_web_origin,
      local.workloads["identity"].env.IDENTITY_ALLOW_ACADEMIC_HTTP_ORIGIN == "true",
      local.workloads["patient"].env.PATIENT_ALLOWED_ORIGINS == local.academic_web_origin,
      local.workloads["appointment"].env.APPOINTMENT_ALLOWED_ORIGINS == local.academic_web_origin
    ])
    error_message = "The academic S3 Website origin must reach the identity and patient services."
  }

  assert {
    condition     = contains(keys(module.api_gateway.resources.routes), "OPTIONS /api/v1/auth/refresh")
    error_message = "The academic API must expose the refresh CORS preflight route."
  }
}

run "prod_rejects_academic_http_api" {
  command = plan

  variables {
    deployment = merge(var.deployment, {
      load_balancer = { academic_http_api = true }
      http_api      = {}
    })
  }

  expect_failures = [terraform_data.guardrails]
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
        max_capacity  = 1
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
      alltrue([for svc in aws_ecs_service.app : svc.deployment_circuit_breaker[0].enable && svc.deployment_circuit_breaker[0].rollback]),
      alltrue([for endpoint in aws_vpc_endpoint.interface : length(endpoint.subnet_ids) == 1]),
      alltrue([for target in aws_appautoscaling_target.app : target.min_capacity == 1 && target.max_capacity == 1]),
      toset([for policy in aws_appautoscaling_policy.app : policy.target_tracking_scaling_policy_configuration[0].target_value]) == toset([55, 75]),
      aws_ecs_service.app["identity"].health_check_grace_period_seconds == 180,
      aws_ecs_service.app["patient"].health_check_grace_period_seconds == 120,
      module.load_balancer.resources.target_groups["identity"].port == 8081,
      module.load_balancer.resources.target_groups["identity"].protocol == "HTTPS",
      module.load_balancer.resources.target_groups["identity"].health_check[0].protocol == "HTTPS",
      module.load_balancer.resources.target_groups["identity"].health_check[0].path == "/api/v1/permissions",
      module.load_balancer.resources.target_groups["identity"].health_check[0].matcher == "401",
      module.load_balancer.resources.target_groups["identity"].health_check[0].interval == 15,
      module.load_balancer.resources.target_groups["patient"].health_check[0].interval == 60,
      module.load_balancer.resources.alb[0].desync_mitigation_mode == "strictest",
      module.load_balancer.resources.egress_rules["identity"].referenced_security_group_id == module.security.app_security_group_ids["identity"],
      module.load_balancer.resources.egress_rules["identity"].from_port == 8081,
      module.load_balancer.resources.ingress_rules["identity"].referenced_security_group_id == module.load_balancer.resources.security_group[0].id,
      module.load_balancer.resources.ingress_rules["identity"].from_port == 8081,
      local.workloads["identity"].env.SERVER_SSL_ENABLED == "true",
      local.workloads["identity"].secret_fields.SERVER_KEYSTORE_B64 == "server_keystore_b64",
      length(module.load_balancer.resources.alb[0].subnets) == 2,
      length(module.api_gateway.resources.vpc_link) == 0,
      length(module.api_gateway.resources.alb_ingress_rules) == 0,
      alltrue([for workload in values(local.workloads) : startswith(workload.image, "763348635102.dkr.ecr.us-east-1.amazonaws.com/")]),
      alltrue([for name in ["ecr.api", "ecr.dkr"] : alltrue([for resource in jsondecode(aws_vpc_endpoint.interface[name].policy).Statement[1].Resource : startswith(resource, "arn:aws:ecr:us-east-1:763348635102:repository/")])]),
      length(module.bastion) == 0,
    ])
    error_message = "QA Identity must retain one task, TLS and scoped ALB access while allowing Spring startup; Patient capacity and health checks remain unchanged."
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
      alltrue([for workload in values(local.workloads) : startswith(workload.image, "767398101419.dkr.ecr.us-east-1.amazonaws.com/")]),
      alltrue([for name in ["ecr.api", "ecr.dkr"] : alltrue([for resource in jsondecode(aws_vpc_endpoint.interface[name].policy).Statement[1].Resource : startswith(resource, "arn:aws:ecr:us-east-1:767398101419:repository/")])]),
      local.runtime_account == "767398101419",
      length(module.bastion) == 0,
    ])
    error_message = "PROD must plan two private replicas per service over two AZs with scaling and rolling rollback."
  }

  assert {
    condition = alltrue([
      module.load_balancer.resources.alb[0].internal, length(module.load_balancer.resources.alb[0].subnets) == 2,
      module.load_balancer.resources.alb[0].desync_mitigation_mode == "strictest",
      module.load_balancer.resources.https_listener[0].default_action[0].fixed_response[0].status_code == "404",
      toset(keys(module.load_balancer.resources.target_groups)) == toset(["identity", "patient"]),
      alltrue([for service, group in module.load_balancer.resources.target_groups : group.protocol == "HTTPS" && group.target_type == "ip" &&
        group.health_check[0].protocol == "HTTPS" && group.health_check[0].matcher == "401" &&
        !startswith(group.health_check[0].path, "/actuator") &&
        one(aws_ecs_service.app[service].load_balancer).target_group_arn == group.arn &&
        module.load_balancer.resources.ingress_rules[service].from_port == group.port &&
        module.load_balancer.resources.ingress_rules[service].referenced_security_group_id == module.load_balancer.resources.security_group[0].id &&
      module.load_balancer.resources.egress_rules[service].referenced_security_group_id == module.security.app_security_group_ids[service]]),
      module.api_gateway.resources.alb_ingress_rules[0].referenced_security_group_id == module.api_gateway.resources.security_group[0].id,
      module.api_gateway.resources.alb_ingress_rules[0].from_port == 443,
      module.api_gateway.resources.alb_ingress_rules[0].cidr_ipv4 == null,
      module.security.identity_patient_rule.patient_security_group_id == module.security.app_security_group_ids["patient"],
      length(module.load_balancer.resources.listener_rules) == 20,
      alltrue(flatten([for rule in module.load_balancer.resources.listener_rules : [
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
      module.api_gateway.resources.api[0].disable_execute_api_endpoint,
      length(module.api_gateway.resources.nlb_integrations) == 0,
      length(module.api_gateway.resources.domain) == 0,
      alltrue([for workload in local.workloads :
        !contains(keys(workload.secret_fields), "GATEWAY_KEYSTORE_B64") &&
        !contains(keys(workload.env), "GATEWAY_TLS_SERVER_NAME")
      ]),
      module.api_gateway.resources.alb_integrations[0].integration_uri == module.load_balancer.resources.https_listener[0].arn,
      module.api_gateway.resources.alb_integrations[0].connection_type == "VPC_LINK",
      module.api_gateway.resources.alb_integrations[0].connection_id == module.api_gateway.resources.vpc_link[0].id,
      module.api_gateway.resources.alb_integrations[0].tls_config[0].server_name_to_verify == "example.invalid",
      length(module.api_gateway.resources.alb_integrations[0].request_parameters) == 1,
      module.api_gateway.resources.alb_integrations[0].request_parameters["overwrite:path"] == "$request.path",
      alltrue([for route in module.api_gateway.resources.routes : can(regex("^(GET|POST|PUT|PATCH|OPTIONS) /api/v1/(auth|users|roles|permissions|patients)(/[^*+]+)?$", route.route_key))]),
      module.api_gateway.resources.routes["POST /api/v1/auth/login"].authorization_type == "NONE",
      module.api_gateway.resources.routes["POST /api/v1/auth/refresh"].authorization_type == "NONE",
      contains(keys(module.api_gateway.resources.routes), "PUT /api/v1/patients/{id}/assignment"),
      length(module.api_gateway.resources.routes) == 44,
      module.api_gateway.resources.stage[0].default_route_settings[0].throttling_rate_limit == 25,
      module.api_gateway.resources.stage[0].default_route_settings[0].throttling_burst_limit == 50,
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
      length(module.api_gateway.resources.api) == 0,
      length(module.load_balancer.resources.alb) == 1,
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
      length(module.load_balancer.resources.alb) == 0, length(module.load_balancer.resources.target_groups) == 0,
      length(module.api_gateway.resources.vpc_link) == 0, length(aws_vpc_endpoint.interface) == 0,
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
