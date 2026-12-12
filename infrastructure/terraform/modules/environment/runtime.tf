locals {
  ports = {
    identity    = 8081
    patient     = 8082
    appointment = 8083
  }
  health_paths = {
    identity    = "/actuator/health"
    patient     = "/actuator/health/readiness"
    appointment = "/actuator/health/readiness"
  }
  env = {
    for service in local.active_runtime ? local.services : toset([]) : service => merge({
      SERVER_ADDRESS                = "0.0.0.0"
      SERVER_SSL_ENABLED            = "true"
      SERVER_SSL_KEY_STORE_TYPE     = "PKCS12"
      MANAGEMENT_SERVER_ADDRESS     = "127.0.0.1"
      MANAGEMENT_SERVER_PORT        = "9090"
      MANAGEMENT_SERVER_SSL_ENABLED = "false"
      SPRING_DATASOURCE_USERNAME    = try(module.database[0].services[service].user, "")
      DB_JDBC_URL                   = try("jdbc:postgresql://${module.database[0].services[service].host}:5432/${module.database[0].services[service].name}?sslmode=verify-full", "")
      }, service == "identity" ? {
      IDENTITY_JWT_ISSUER   = "urn:alergoassist:identity:${var.name}"
      IDENTITY_JWT_AUDIENCE = "alergoassist-api-${var.name}"
      } : service == "patient" ? {
      PATIENT_JWT_ISSUER                = "urn:alergoassist:identity:${var.name}"
      PATIENT_JWT_AUDIENCE              = "alergoassist-api-${var.name}"
      PATIENT_IDENTITY_BASE_URL         = "https://identity.${local.namespace}:8081"
      PATIENT_IDENTITY_ALLOW_LOCAL_HTTP = "false"
      } : {
      APPOINTMENT_JWT_ISSUER        = "urn:alergoassist:identity:${var.name}"
      APPOINTMENT_JWT_AUDIENCE      = "alergoassist-api-${var.name}"
      APPOINTMENT_IDENTITY_BASE_URL = "https://identity.${local.namespace}:8081"
      APPOINTMENT_PATIENT_BASE_URL  = "https://patient.${local.namespace}:8082"
      APPOINTMENT_ALLOW_LOCAL_HTTP  = "false"
      APPOINTMENT_SCHEDULE_ZONE     = "America/Guayaquil"
      }, length(local.settings.cors_allowed_origins) > 0 ? {
      "${upper(service)}_ALLOWED_ORIGINS" = join(",", local.settings.cors_allowed_origins)
      } : {}, contains(keys(local.gateway_tls_server_names), service) ? {
      GATEWAY_TLS_SERVER_NAME = local.gateway_tls_server_names[service]
      } : {}, service == "identity" && local.settings.ad != null ? {
      IDENTITY_AD_ENABLED          = "true"
      IDENTITY_AD_URL              = "ldaps://${local.settings.ad.hostname}:636"
      IDENTITY_AD_BASE_DN          = local.settings.ad.base_dn
      IDENTITY_AD_USER_SEARCH_BASE = local.settings.ad.user_search_base
    } : {})
  }
  secret_fields = {
    SPRING_DATASOURCE_PASSWORD    = "db_password"
    JWT_PUBLIC_PEM                = "jwt_public_pem"
    RDS_CA_PEM                    = "rds_ca_pem"
    SERVER_KEYSTORE_B64           = "server_keystore_b64"
    SERVER_SSL_KEY_STORE_PASSWORD = "server_keystore_password"
  }
  ad_secret_fields = {
    AD_TRUSTSTORE_B64                = "ad_truststore_b64"
    IDENTITY_AD_TRUST_STORE_PASSWORD = "ad_truststore_password"
    IDENTITY_AD_SERVICE_PRINCIPAL    = "ad_bind_principal"
    AD_BIND_PASSWORD                 = "ad_bind_password"
  }
  service_secret_fields = {
    for service in local.services : service => merge(
      local.secret_fields,
      contains(keys(local.gateway_tls_server_names), service) ? {
        GATEWAY_KEYSTORE_B64      = "gateway_keystore_b64"
        GATEWAY_KEYSTORE_PASSWORD = "gateway_keystore_password"
      } : {},
      service == "identity" ? { JWT_PRIVATE_PEM = "jwt_private_pem" } : {},
      service == "patient" && local.settings.patient_identity_private_ca ? {
        PATIENT_TLS_TRUSTSTORE_B64 = "identity_tls_truststore_b64"
      } : {},
      service == "identity" && local.settings.ad != null ? local.ad_secret_fields : {}
    )
  }
  workloads = {
    for service, env in local.env : service => {
      image         = try("${local.shared_account}.dkr.ecr.${local.region}.amazonaws.com/${local.images[service].repository}@${local.images[service].digest}", "")
      port          = local.ports[service]
      env           = env
      secret_arn    = try(aws_secretsmanager_secret.application[service].arn, "")
      secret_fields = local.service_secret_fields[service]
      entrypoint    = ["/bin/sh", "-ec"]
      command = [replace(
        templatefile("${path.module}/start.sh.tftpl", {
          identity                    = service == "identity"
          ad                          = service == "identity" && local.settings.ad != null
          ec2                         = local.ec2
          patient_identity_private_ca = service == "patient" && local.settings.patient_identity_private_ca
          appointment                 = service == "appointment"
          gateway_tls                 = contains(keys(local.gateway_tls_server_names), service)
          fields                      = keys(local.service_secret_fields[service])
        }),
        "\r\n",
        "\n",
      )]
      healthcheck = "wget -q -T 3 -O /dev/null http://127.0.0.1:9090${local.health_paths[service]}"
    }
  }
}

resource "aws_cloudwatch_log_group" "app" {
  for_each          = local.workloads
  name              = "/alergoassist/${var.name}/${each.key}"
  retention_in_days = var.name == "prod" ? 30 : 7
  kms_key_id        = local.settings.log_kms_key_arn
}

resource "aws_service_discovery_private_dns_namespace" "app" {
  count = local.cloud_map ? 1 : 0
  name  = local.namespace
  vpc   = aws_vpc.this.id
}

resource "aws_service_discovery_service" "app" {
  for_each = local.cloud_map ? local.workloads : {}
  name     = each.key

  dns_config {
    namespace_id   = aws_service_discovery_private_dns_namespace.app[0].id
    routing_policy = "MULTIVALUE"

    dns_records {
      ttl  = 30
      type = "A"
    }
  }

  health_check_custom_config {}
}

resource "aws_ecs_cluster" "app" {
  count = local.fargate ? 1 : 0
  name  = local.name
}

resource "aws_ecs_task_definition" "app" {
  for_each                 = local.fargate ? local.workloads : {}
  family                   = "${local.name}-${each.key}"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = 512
  memory                   = 1024
  execution_role_arn       = try(local.settings.execution_role_arns[each.key], null)
  enable_fault_injection   = var.name == "qa" ? false : null

  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "X86_64"
  }

  volume {
    name                = "scratch"
    configure_at_launch = false
  }

  container_definitions = jsonencode([{
    name                   = "prepare-scratch"
    image                  = each.value.image
    user                   = "0:0"
    essential              = false
    readonlyRootFilesystem = true
    entryPoint             = ["/bin/sh", "-ec"]
    command                = ["chmod 1777 /tmp"]
    mountPoints            = [{ sourceVolume = "scratch", containerPath = "/tmp", readOnly = false }]
    linuxParameters        = { capabilities = { add = [], drop = ["ALL"] } }
    environment            = []
    portMappings           = []
    systemControls         = []
    volumesFrom            = []
    }, {
    name                   = each.key
    image                  = each.value.image
    user                   = "10001:10001"
    essential              = true
    readonlyRootFilesystem = true
    mountPoints            = [{ sourceVolume = "scratch", containerPath = "/tmp", readOnly = false }]
    dependsOn              = [{ containerName = "prepare-scratch", condition = "SUCCESS" }]
    linuxParameters        = { capabilities = { add = [], drop = ["ALL"] } }
    entryPoint             = each.value.entrypoint
    command                = each.value.command
    portMappings           = [{ containerPort = each.value.port, hostPort = each.value.port, protocol = "tcp" }]
    systemControls         = []
    volumesFrom            = []
    environment            = [for name, value in each.value.env : { name = name, value = value }]
    secrets = [
      for name, field in each.value.secret_fields :
      { name = name, valueFrom = "${each.value.secret_arn}:${field}::" }
    ]
    healthCheck = {
      command     = ["CMD-SHELL", each.value.healthcheck]
      interval    = 10
      timeout     = 5
      retries     = 5
      startPeriod = 90
    }
    logConfiguration = {
      logDriver = "awslogs"
      options = {
        awslogs-group         = aws_cloudwatch_log_group.app[each.key].name
        awslogs-region        = local.region
        awslogs-stream-prefix = "ecs"
        mode                  = "non-blocking"
      }
    }
  }])
}

resource "aws_ecs_service" "app" {
  for_each                           = local.fargate ? local.workloads : {}
  name                               = each.key
  cluster                            = aws_ecs_cluster.app[0].id
  task_definition                    = aws_ecs_task_definition.app[each.key].arn
  launch_type                        = "FARGATE"
  platform_version                   = "LATEST"
  desired_count                      = local.settings.start_fargate ? local.scaling_min : 0
  enable_execute_command             = false
  availability_zone_rebalancing      = "ENABLED"
  deployment_minimum_healthy_percent = 100
  deployment_maximum_percent         = 200
  health_check_grace_period_seconds = local.load_balancer || local.private_nlb_attached ? (
    var.name == "qa" && each.key == "identity" && local.load_balancer ? 180 : 120
  ) : null

  network_configuration {
    subnets          = local.fargate_subnet_ids
    security_groups  = [aws_security_group.app[each.key].id]
    assign_public_ip = false
  }

  dynamic "load_balancer" {
    for_each = concat(
      local.load_balancer ? [aws_lb_target_group.app[each.key].arn] : [],
      local.private_nlb_attached ? [aws_lb_target_group.discovery[each.key].arn] : [],
    )
    content {
      target_group_arn = load_balancer.value
      container_name   = each.key
      container_port   = each.value.port
    }
  }

  dynamic "service_registries" {
    for_each = local.cloud_map ? [aws_service_discovery_service.app[each.key].arn] : []
    content {
      registry_arn = service_registries.value
    }
  }

  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  lifecycle {
    # Application Auto Scaling owns desired capacity after service creation.
    ignore_changes = [desired_count]
  }

  depends_on = [
    aws_route_table_association.app,
    aws_vpc_endpoint.interface,
    aws_vpc_security_group_ingress_rule.endpoints_from_app,
    aws_vpc_security_group_egress_rule.app_to_endpoints,
    aws_vpc_security_group_egress_rule.app_to_s3,
    aws_lb_listener_rule.api,
    aws_vpc_security_group_ingress_rule.app_from_alb,
    aws_vpc_security_group_egress_rule.alb_to_app,
    aws_lb_listener.discovery,
    aws_vpc_security_group_ingress_rule.app_from_discovery,
    aws_vpc_security_group_egress_rule.discovery_to_app,
    aws_route53_record.discovery,
    module.database,
  ]
}

resource "aws_instance" "app" {
  for_each                    = local.ec2 ? local.workloads : {}
  ami                         = try(local.settings.ec2.ami_id, null)
  instance_type               = try(local.settings.ec2.instance_type, null)
  iam_instance_profile        = try(local.settings.ec2.instance_profiles[each.key], null)
  subnet_id                   = aws_subnet.app["0"].id
  vpc_security_group_ids      = [aws_security_group.app[each.key].id]
  associate_public_ip_address = false
  ebs_optimized               = true

  dynamic "credit_specification" {
    for_each = startswith(try(local.settings.ec2.instance_type, ""), "t") ? [true] : []
    content {
      cpu_credits = "standard"
    }
  }

  metadata_options {
    http_tokens                 = "required"
    http_put_response_hop_limit = 1
  }

  root_block_device {
    encrypted   = true
    volume_type = "gp3"
    volume_size = 20
  }

  tags = { Name = "${local.name}-${each.key}" }
}

resource "aws_route53_zone" "ec2" {
  count = local.ec2 ? 1 : 0
  name  = local.namespace

  vpc {
    vpc_id = aws_vpc.this.id
  }
}

resource "aws_route53_record" "ec2" {
  for_each = aws_instance.app
  zone_id  = aws_route53_zone.ec2[0].zone_id
  name     = "${each.key}.${local.namespace}"
  type     = "A"
  ttl      = 30
  records  = [each.value.private_ip]
}

output "handoff" {
  value = {
    vpc_id              = aws_vpc.this.id
    peering_id          = try(aws_vpc_peering_connection.shared[0].id, null)
    vpc_cidr            = var.cidr
    application_subnets = [for subnet in aws_subnet.app : subnet.cidr_block]
    application_sg_ids  = { for service, sg in aws_security_group.app : service => sg.id }
    database_isolation  = local.isolation
    databases           = try(module.database[0].services, {})
    database_admin_arns = try(module.database[0].admin_secrets, {})
    database_instances  = try(module.database[0].instance_ids, {})
    runtime_secret_arns = { for service, secret in aws_secretsmanager_secret.application : service => secret.arn }
    private_dns         = local.active_runtime ? { for service in local.services : service => "${service}.${local.namespace}" } : {}
    ec2_instance_ids    = { for service, instance in aws_instance.app : service => instance.id }
    ec2_workloads       = local.ec2 ? local.workloads : {}
    ecs_cluster         = try(aws_ecs_cluster.app[0].name, null)
    ecs_services        = { for service, config in aws_ecs_service.app : service => config.name }
    interface_endpoints = { for name, endpoint in aws_vpc_endpoint.interface : name => endpoint.id }
    internal_alb_arn    = try(aws_lb.app[0].arn, null)
    target_group_arns   = { for service, group in aws_lb_target_group.app : service => group.arn }
    http_api_id         = try(aws_apigatewayv2_api.app[0].id, null)
    vpc_link_id         = try(aws_apigatewayv2_vpc_link.app[0].id, null)
    log_groups          = { for service, group in aws_cloudwatch_log_group.app : service => group.name }
  }
}
