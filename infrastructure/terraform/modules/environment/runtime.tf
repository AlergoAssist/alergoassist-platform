locals {
  ports = {
    identity     = 8081
    patient      = 8082
    appointment  = 8083
    notification = 8085
    consultation = 8084
  }
  health_paths = {
    identity     = "/actuator/health"
    patient      = "/actuator/health/readiness"
    appointment  = "/actuator/health/readiness"
    notification = "/actuator/health/readiness"
    consultation = "/actuator/health/readiness"
  }
  ingress_ports = {
    for service, port in merge(local.ports, local.consultation_enabled ? { consultation = 8085 } : {}) :
    service => port if contains(local.services, service)
  }
  consultation_envoy_configuration = jsonencode({
    admin = {
      access_log_path = "/dev/stdout"
      address         = { socket_address = { address = "127.0.0.1", port_value = 9901 } }
    }
    static_resources = {
      listeners = [{
        name    = "grpc_web_listener"
        address = { socket_address = { address = "0.0.0.0", port_value = 8085 } }
        filter_chains = [{ filters = [{
          name = "envoy.filters.network.http_connection_manager"
          typed_config = {
            "@type"     = "type.googleapis.com/envoy.extensions.filters.network.http_connection_manager.v3.HttpConnectionManager"
            stat_prefix = "consultation_grpc_web"
            codec_type  = "AUTO"
            access_log = [{
              name         = "envoy.access_loggers.stdout"
              typed_config = { "@type" = "type.googleapis.com/envoy.extensions.access_loggers.stream.v3.StdoutAccessLog" }
            }]
            route_config = {
              name = "consultation_route"
              virtual_hosts = [{
                name    = "consultation"
                domains = ["*"]
                cors = {
                  allow_origin_string_match = [for origin in local.cors_origins : { exact = origin }]
                  allow_methods             = "POST,OPTIONS"
                  allow_headers             = "authorization,content-type,x-grpc-web,x-correlation-id,grpc-timeout"
                  expose_headers            = "grpc-status,grpc-message"
                }
                routes = [
                  { match = { path = "/ready" }, direct_response = { status = 200 } },
                  { match = { prefix = "/grpc/consultation/" }, route = { cluster = "consultation_service", prefix_rewrite = "/", timeout = "10s" } },
                ]
              }]
            }
            http_filters = [
              { name = "envoy.filters.http.cors", typed_config = { "@type" = "type.googleapis.com/envoy.extensions.filters.http.cors.v3.Cors" } },
              { name = "envoy.filters.http.grpc_web", typed_config = { "@type" = "type.googleapis.com/envoy.extensions.filters.http.grpc_web.v3.GrpcWeb" } },
              { name = "envoy.filters.http.router", typed_config = { "@type" = "type.googleapis.com/envoy.extensions.filters.http.router.v3.Router" } },
            ]
          }
        }] }]
      }]
      clusters = [{
        name                   = "consultation_service"
        type                   = "STATIC"
        connect_timeout        = "1s"
        lb_policy              = "ROUND_ROBIN"
        http2_protocol_options = {}
        load_assignment = {
          cluster_name = "consultation_service"
          endpoints    = [{ lb_endpoints = [{ endpoint = { address = { socket_address = { address = "127.0.0.1", port_value = 9094 } } } }] }]
        }
        transport_socket = {
          name = "envoy.transport_sockets.tls"
          typed_config = {
            "@type" = "type.googleapis.com/envoy.extensions.transport_sockets.tls.v3.UpstreamTlsContext"
            sni     = local.settings.consultation_grpc_server_name
            common_tls_context = {
              validation_context = {
                trusted_ca                    = { filename = "/etc/envoy/consultation-ca.pem" }
                match_typed_subject_alt_names = [{ san_type = "DNS", matcher = { exact = local.settings.consultation_grpc_server_name } }]
              }
            }
          }
        }
      }]
    }
  })
  env = {
    for service in local.active_runtime ? local.services : toset([]) : service => merge({
      SERVER_ADDRESS                = "0.0.0.0"
      SERVER_SSL_ENABLED            = "true"
      SERVER_SSL_KEY_STORE_TYPE     = "PKCS12"
      MANAGEMENT_SERVER_ADDRESS     = "127.0.0.1"
      MANAGEMENT_SERVER_PORT        = "9090"
      MANAGEMENT_SERVER_SSL_ENABLED = "false"
      }, service != "notification" ? {
      SPRING_DATASOURCE_USERNAME = try(module.database[0].services[service].user, "")
      DB_JDBC_URL                = try("jdbc:postgresql://${module.database[0].services[service].host}:5432/${module.database[0].services[service].name}?sslmode=verify-full", "")
      } : {}, service == "identity" ? {
      IDENTITY_JWT_ISSUER           = "urn:alergoassist:identity:${var.name}"
      IDENTITY_JWT_AUDIENCE         = "alergoassist-api-${var.name}"
      IDENTITY_SERVICE_PRINCIPAL_ID = local.settings.notification_service_principal_id
      } : service == "patient" ? {
      PATIENT_JWT_ISSUER                = "urn:alergoassist:identity:${var.name}"
      PATIENT_JWT_AUDIENCE              = "alergoassist-api-${var.name}"
      PATIENT_SERVICE_ISSUER            = "urn:alergoassist:identity:${var.name}"
      PATIENT_IDENTITY_BASE_URL         = "https://identity.${local.namespace}:8081"
      PATIENT_IDENTITY_ALLOW_LOCAL_HTTP = "false"
      PATIENT_N8N_WEBHOOK_URL           = local.notification_auxiliary_enabled ? "https://${local.settings.notification_auxiliary_host.private_dns_name}:5678/webhook/alergoassist/patient-assigned" : ""
      PATIENT_OUTBOX_ENABLED            = tostring(local.notification_auxiliary_enabled && local.settings.notification_messaging_enabled)
      } : service == "appointment" ? {
      APPOINTMENT_JWT_ISSUER        = "urn:alergoassist:identity:${var.name}"
      APPOINTMENT_JWT_AUDIENCE      = "alergoassist-api-${var.name}"
      APPOINTMENT_IDENTITY_BASE_URL = "https://identity.${local.namespace}:8081"
      APPOINTMENT_PATIENT_BASE_URL  = "https://patient.${local.namespace}:8082"
      APPOINTMENT_ALLOW_LOCAL_HTTP  = "false"
      APPOINTMENT_SCHEDULE_ZONE     = "America/Guayaquil"
      APPOINTMENT_KAFKA_PROTOCOL    = local.notification_auxiliary_enabled ? "SSL" : "PLAINTEXT"
      APPOINTMENT_KAFKA_BOOTSTRAP   = local.notification_auxiliary_enabled ? "${local.settings.notification_auxiliary_host.private_dns_name}:9092" : ""
      APPOINTMENT_RABBIT_URI        = local.notification_auxiliary_enabled ? "amqps://${local.settings.notification_auxiliary_host.private_dns_name}:5672" : ""
      APPOINTMENT_MESSAGING_ENABLED = tostring(local.notification_auxiliary_enabled && local.settings.notification_messaging_enabled)
      } : service == "notification" ? {
      NOTIFICATION_DYNAMODB_REGION        = local.region
      NOTIFICATION_DYNAMODB_TABLE         = "alergoassist-${var.name}-notifications"
      NOTIFICATION_JWT_ISSUER             = "urn:alergoassist:identity:${var.name}"
      NOTIFICATION_JWT_AUDIENCE           = "alergoassist-api-${var.name}"
      NOTIFICATION_SERVICE_AUDIENCE       = "alergoassist-notifications-internal"
      NOTIFICATION_SERVICE_PRINCIPAL_ID   = local.settings.notification_service_principal_id
      NOTIFICATION_MESSAGING_ENABLED      = tostring(local.notification_auxiliary_enabled && local.settings.notification_messaging_enabled)
      NOTIFICATION_CONTACT_ENABLED        = tostring(local.settings.notification_contact_enabled)
      NOTIFICATION_MAIL_ENABLED           = tostring(local.settings.notification_mail_enabled)
      NOTIFICATION_SMTP_HOST              = local.settings.notification_smtp_host
      NOTIFICATION_SMTP_PORT              = tostring(local.settings.notification_smtp_port)
      NOTIFICATION_SMTP_AUTH              = tostring(local.settings.notification_smtp_auth)
      NOTIFICATION_SMTP_STARTTLS          = tostring(local.settings.notification_smtp_starttls)
      NOTIFICATION_MAIL_ALLOWED_RECIPIENT = local.settings.notification_mail_allowed_recipient
      NOTIFICATION_PATIENT_BASE_URL       = "https://patient.${local.namespace}:8082"
      NOTIFICATION_IDENTITY_BASE_URL      = "https://identity.${local.namespace}:8081"
      NOTIFICATION_ALLOWED_ORIGINS        = join(",", local.cors_origins)
      NOTIFICATION_KAFKA_PROTOCOL         = local.notification_auxiliary_enabled ? "SSL" : "PLAINTEXT"
      NOTIFICATION_KAFKA_BOOTSTRAP        = local.notification_auxiliary_enabled ? "${local.settings.notification_auxiliary_host.private_dns_name}:9092" : ""
      NOTIFICATION_RABBIT_URI             = local.notification_auxiliary_enabled ? "amqps://${local.settings.notification_auxiliary_host.private_dns_name}:5672" : ""
      } : {
      CONSULTATION_JWT_ISSUER            = "urn:alergoassist:identity:${var.name}"
      CONSULTATION_JWT_AUDIENCE          = "alergoassist-api-${var.name}"
      CONSULTATION_APPOINTMENT_ORIGIN    = "https://appointment.${local.namespace}:8083"
      CONSULTATION_GRPC_PORT             = "9094"
      CONSULTATION_GRPC_TLS_ENABLED      = "true"
      CONSULTATION_GRPC_REQUIRE_DEADLINE = "true"
      CONSULTATION_KAFKA_ENABLED         = "false"
      }, length(local.cors_origins) > 0 ? {
      "${upper(service)}_ALLOWED_ORIGINS" = join(",", local.cors_origins)
      } : {}, service == "identity" && local.academic_http_api ? {
      IDENTITY_ALLOW_ACADEMIC_HTTP_ORIGIN = "true"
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
  notification_auxiliary_secret_arn    = trimspace(try(local.settings.notification_auxiliary_secret_arn, ""))
  notification_auxiliary_ca_secret_arn = trimspace(try(local.settings.notification_auxiliary_ca_secret_arn, ""))
  auxiliary_secret_refs = local.notification_auxiliary_secret_arn == "" ? {} : {
    appointment  = { APPOINTMENT_RABBIT_URI = "${local.notification_auxiliary_secret_arn}:rabbit_uri::" }
    notification = { NOTIFICATION_RABBIT_URI = "${local.notification_auxiliary_secret_arn}:rabbit_uri::" }
    patient      = { PATIENT_N8N_WEBHOOK_SECRET = "${local.notification_auxiliary_secret_arn}:patient_webhook_secret::" }
  }
  notification_ca_secret_refs = local.notification_auxiliary_ca_secret_arn == "" ? {} : {
    notification = { NOTIFICATION_QA_CA_PEM = "${local.notification_auxiliary_ca_secret_arn}:qa_ca_pem::" }
  }
  notification_n8n_secret_refs = local.notification_auxiliary_secret_arn == "" || !local.notification_auxiliary_enabled || !local.settings.notification_messaging_enabled ? {} : {
    identity = {
      IDENTITY_SERVICE_CLIENT_ID     = "${local.notification_auxiliary_secret_arn}:n8n_service_client_id::"
      IDENTITY_SERVICE_CLIENT_SECRET = "${local.notification_auxiliary_secret_arn}:n8n_service_client_secret::"
    }
  }
  notification_contact_secret_refs = local.notification_auxiliary_secret_arn == "" || !local.notification_auxiliary_enabled || !local.settings.notification_contact_enabled ? {} : {
    identity = {
      IDENTITY_NOTIFICATION_CLIENT_ID     = "${local.notification_auxiliary_secret_arn}:notification_patient_client_id::"
      IDENTITY_NOTIFICATION_CLIENT_SECRET = "${local.notification_auxiliary_secret_arn}:notification_patient_client_secret::"
      IDENTITY_NOTIFICATION_PRINCIPAL_ID  = "${local.notification_auxiliary_secret_arn}:notification_contact_principal_id::"
    }
    patient = {
      PATIENT_SERVICE_PRINCIPAL_ID = "${local.notification_auxiliary_secret_arn}:notification_contact_principal_id::"
    }
    notification = {
      NOTIFICATION_PATIENT_CLIENT_ID     = "${local.notification_auxiliary_secret_arn}:notification_patient_client_id::"
      NOTIFICATION_PATIENT_CLIENT_SECRET = "${local.notification_auxiliary_secret_arn}:notification_patient_client_secret::"
    }
  }
  notification_mail_secret_refs = local.settings.notification_mail_secret_arn == "" || !local.settings.notification_mail_enabled ? {} : {
    notification = {
      NOTIFICATION_MAIL_FROM     = "${local.settings.notification_mail_secret_arn}:username::"
      NOTIFICATION_SMTP_USERNAME = "${local.settings.notification_mail_secret_arn}:username::"
      NOTIFICATION_SMTP_PASSWORD = "${local.settings.notification_mail_secret_arn}:password::"
    }
  }
  ad_secret_fields = {
    AD_TRUSTSTORE_B64                = "ad_truststore_b64"
    IDENTITY_AD_TRUST_STORE_PASSWORD = "ad_truststore_password"
    IDENTITY_AD_SERVICE_PRINCIPAL    = "ad_bind_principal"
    AD_BIND_PASSWORD                 = "ad_bind_password"
  }
  service_secret_fields = {
    for service in local.services : service => merge(
      service == "notification" ? {
        JWT_PUBLIC_PEM                = "jwt_public_pem"
        SERVER_KEYSTORE_B64           = "server_keystore_b64"
        SERVER_SSL_KEY_STORE_PASSWORD = "server_keystore_password"
      } : local.secret_fields,
      contains(keys(local.gateway_tls_server_names), service) ? {
        GATEWAY_KEYSTORE_B64      = "gateway_keystore_b64"
        GATEWAY_KEYSTORE_PASSWORD = "gateway_keystore_password"
      } : {},
      service == "identity" ? { JWT_PRIVATE_PEM = "jwt_private_pem" } : {},
      service == "patient" && local.settings.patient_identity_private_ca ? {
        PATIENT_TLS_TRUSTSTORE_B64      = "identity_tls_truststore_b64"
        PATIENT_TLS_TRUSTSTORE_PASSWORD = "identity_tls_truststore_password"
      } : {},
      service == "notification" && local.settings.patient_identity_private_ca ? {
        PATIENT_TLS_TRUSTSTORE_B64      = "identity_tls_truststore_b64"
        PATIENT_TLS_TRUSTSTORE_PASSWORD = "identity_tls_truststore_password"
      } : {},
      service == "appointment" ? {
        PATIENT_TLS_TRUSTSTORE_B64      = "identity_tls_truststore_b64"
        PATIENT_TLS_TRUSTSTORE_PASSWORD = "identity_tls_truststore_password"
      } : {},
      service == "consultation" ? {
        APPOINTMENT_TLS_TRUSTSTORE_B64 = "appointment_tls_truststore_b64"
        GRPC_CERTIFICATE_PEM           = "grpc_certificate_pem"
        GRPC_PRIVATE_KEY_PEM           = "grpc_private_key_pem"
      } : {},
      service == "notification" && local.notification_auxiliary_secret_arn == "" ? {
        NOTIFICATION_PATIENT_CLIENT_ID     = "notification_patient_client_id"
        NOTIFICATION_PATIENT_CLIENT_SECRET = "notification_patient_client_secret"
      } : {},
      service == "identity" && local.settings.ad != null ? local.ad_secret_fields : {},
      service == "identity" && local.settings.identity_bootstrap.enabled ? {
        IDENTITY_BOOTSTRAP_PASSWORD = "identity_bootstrap_password"
      } : {}
    )
  }
  envoy_secret_fields = {
    for service in local.services : service => service == "consultation" ? {
      ENVOY_UPSTREAM_CA_PEM = "consultation_grpc_ca_pem"
    } : {}
  }
  workloads = {
    for service, env in local.env : service => {
      image               = try("${local.runtime_account}.dkr.ecr.${local.region}.amazonaws.com/${local.images[service].repository}@${local.images[service].digest}", "")
      port                = local.ports[service]
      edge_port           = local.ingress_ports[service]
      edge_container_name = service == "consultation" ? "envoy" : service
      envoy_enabled       = service == "consultation"
      envoy_image         = local.settings.consultation_envoy_image
      envoy_config        = local.consultation_envoy_configuration
      env = {
        for name, value in env : name => value
        if !(local.notification_auxiliary_secret_arn != "" && contains([
          "APPOINTMENT_RABBIT_URI",
          "NOTIFICATION_RABBIT_URI",
          "PATIENT_N8N_WEBHOOK_SECRET",
          "IDENTITY_SERVICE_CLIENT_ID",
          "IDENTITY_SERVICE_CLIENT_SECRET",
          "IDENTITY_NOTIFICATION_CLIENT_ID",
          "IDENTITY_NOTIFICATION_CLIENT_SECRET",
          "IDENTITY_NOTIFICATION_PRINCIPAL_ID",
          "PATIENT_SERVICE_PRINCIPAL_ID",
          "NOTIFICATION_PATIENT_CLIENT_ID",
          "NOTIFICATION_PATIENT_CLIENT_SECRET",
        ], name))
      }
      secret_arn    = try(aws_secretsmanager_secret.application[service].arn, "")
      secret_fields = local.service_secret_fields[service]
      secret_refs = merge(
        try(local.auxiliary_secret_refs[service], {}),
        try(local.notification_ca_secret_refs[service], {}),
        try(local.notification_n8n_secret_refs[service], {}),
        try(local.notification_contact_secret_refs[service], {}),
        try(local.notification_mail_secret_refs[service], {}),
      )
      envoy_secret_fields = local.envoy_secret_fields[service]
      entrypoint          = ["/bin/sh", "-ec"]
      command = [replace(
        templatefile("${path.module}/start.sh.tftpl", {
          identity                      = service == "identity"
          ad                            = service == "identity" && local.settings.ad != null
          patient_identity_private_ca   = service == "patient" && local.settings.patient_identity_private_ca
          appointment                   = service == "appointment"
          consultation                  = service == "consultation"
          notification                  = service == "notification"
          notification_qa_ca            = service == "notification" && local.notification_auxiliary_ca_secret_arn != ""
          database                      = service != "notification"
          gateway_tls                   = contains(keys(local.gateway_tls_server_names), service)
          identity_bootstrap            = service == "identity" && local.settings.identity_bootstrap.enabled
          identity_bootstrap_first_name = local.settings.identity_bootstrap.first_name
          identity_bootstrap_last_name  = local.settings.identity_bootstrap.last_name
          identity_bootstrap_email      = local.settings.identity_bootstrap.email
          identity_bootstrap_username   = local.settings.identity_bootstrap.username
        }),
        "\r\n",
        "\n",
      )]
      healthcheck      = "wget -q -T 3 -O /dev/null http://127.0.0.1:9090${local.health_paths[service]}"
      additional_ports = service == "consultation" ? [9094] : []
    }
  }
  runtime_workloads = {
    for service, workload in local.workloads : service => workload
    if contains(local.runtime_services, service)
  }
}

resource "aws_cloudwatch_log_group" "app" {
  for_each          = local.runtime_workloads
  name              = "/alergoassist/${var.name}/${each.key}"
  retention_in_days = var.name == "prod" ? 30 : 7
  kms_key_id        = local.settings.log_kms_key_arn
}

resource "aws_service_discovery_private_dns_namespace" "app" {
  count = local.cloud_map ? 1 : 0
  name  = local.namespace
  vpc   = local.vpc_id
}

resource "aws_service_discovery_service" "app" {
  for_each = local.cloud_map ? local.runtime_workloads : {}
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
  for_each                 = local.fargate ? local.runtime_workloads : {}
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

  volume {
    name                = "envoy-config"
    configure_at_launch = false
  }

  container_definitions = jsonencode(concat([
    {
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
    },
    ], each.value.envoy_enabled ? tolist([
      {
        name                   = "prepare-envoy"
        image                  = each.value.image
        user                   = "0:0"
        essential              = false
        readonlyRootFilesystem = true
        entryPoint             = ["/bin/sh", "-ec"]
        command                = ["printf '%s' \"$${ENVOY_CONFIG_YAML:?}\" > /config/envoy.yaml; printf '%s' \"$${ENVOY_UPSTREAM_CA_PEM:?}\" > /config/consultation-ca.pem; chmod 0644 /config/envoy.yaml /config/consultation-ca.pem"]
        mountPoints            = [{ sourceVolume = "envoy-config", containerPath = "/config", readOnly = false }]
        dependsOn              = [{ containerName = "prepare-scratch", condition = "SUCCESS" }]
        linuxParameters        = { capabilities = { add = [], drop = ["ALL"] } }
        environment            = [{ name = "ENVOY_CONFIG_YAML", value = each.value.envoy_config }]
        secrets                = [for name, field in each.value.envoy_secret_fields : { name = name, valueFrom = "${each.value.secret_arn}:${field}::" }]
        portMappings           = []
        systemControls         = []
        volumesFrom            = []
      },
      ]) : tolist([]), each.value.envoy_enabled ? tolist([
      {
        name                   = "envoy"
        image                  = each.value.envoy_image
        user                   = "101:101"
        essential              = true
        readonlyRootFilesystem = true
        command                = ["envoy", "-c", "/etc/envoy/envoy.yaml", "--service-node", "consultation-envoy"]
        mountPoints            = [{ sourceVolume = "envoy-config", containerPath = "/etc/envoy", readOnly = true }]
        dependsOn = [
          { containerName = "prepare-envoy", condition = "SUCCESS" },
          { containerName = each.key, condition = "START" },
        ]
        linuxParameters = { capabilities = { add = [], drop = ["ALL"] } }
        environment     = []
        portMappings    = [{ containerPort = each.value.edge_port, hostPort = each.value.edge_port, protocol = "tcp" }]
        systemControls  = []
        volumesFrom     = []
        logConfiguration = {
          logDriver = "awslogs"
          options = {
            awslogs-group         = aws_cloudwatch_log_group.app[each.key].name
            awslogs-region        = local.region
            awslogs-stream-prefix = "envoy"
            mode                  = "non-blocking"
          }
        }
      },
    ]) : tolist([]), [
    {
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
      portMappings = concat(
        [{ containerPort = each.value.port, hostPort = each.value.port, protocol = "tcp" }],
        [for port in each.value.additional_ports : { containerPort = port, hostPort = port, protocol = "tcp" }],
      )
      systemControls = []
      volumesFrom    = []
      environment    = [for name, value in each.value.env : { name = name, value = value }]
      secrets = concat(
        [for name, field in each.value.secret_fields : { name = name, valueFrom = "${each.value.secret_arn}:${field}::" }],
        [for name, value_from in try(each.value.secret_refs, {}) : { name = name, valueFrom = value_from }],
      )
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
    },
  ]))
}

resource "aws_ecs_service" "app" {
  for_each                           = local.fargate ? local.runtime_workloads : {}
  name                               = each.key
  cluster                            = aws_ecs_cluster.app[0].id
  task_definition                    = aws_ecs_task_definition.app[each.key].arn
  launch_type                        = "FARGATE"
  platform_version                   = "LATEST"
  desired_count                      = local.runtime_active ? local.scaling_min : 0
  enable_execute_command             = false
  availability_zone_rebalancing      = "ENABLED"
  deployment_minimum_healthy_percent = 100
  deployment_maximum_percent         = 200
  health_check_grace_period_seconds = local.load_balancer || local.private_nlb_attached ? (
    var.name == "qa" && each.key == "identity" && local.load_balancer ? 180 : 120
  ) : null

  network_configuration {
    subnets          = local.fargate_subnet_ids
    security_groups  = [local.app_security_group_ids[each.key]]
    assign_public_ip = false
  }

  dynamic "load_balancer" {
    for_each = concat(
      local.load_balancer ? [{
        arn            = module.load_balancer.target_group_arns[each.key]
        container_name = each.value.edge_container_name
        container_port = each.value.edge_port
      }] : [],
      local.private_nlb_attached ? [{
        arn            = aws_lb_target_group.discovery[each.key].arn
        container_name = each.key
        container_port = each.value.port
      }] : [],
    )
    content {
      target_group_arn = load_balancer.value.arn
      container_name   = load_balancer.value.container_name
      container_port   = load_balancer.value.container_port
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
    # CD administra las revisiones de aplicación después de crear la línea base.
    ignore_changes = [task_definition, desired_count]
  }

  depends_on = [
    module.network,
    module.security,
    aws_vpc_endpoint.interface,
    aws_vpc_security_group_ingress_rule.endpoints_from_app,
    aws_vpc_security_group_egress_rule.app_to_endpoints,
    aws_vpc_security_group_egress_rule.app_to_s3,
    module.load_balancer,
    aws_lb_listener.discovery,
    aws_vpc_security_group_ingress_rule.app_from_discovery,
    aws_vpc_security_group_egress_rule.discovery_to_app,
    aws_route53_record.discovery,
    module.database,
  ]
}

output "handoff" {
  value = {
    vpc_id                             = local.vpc_id
    peering_id                         = module.network.peering_id
    nat_gateway_id                     = module.network.nat_gateway_id
    vpc_cidr                           = var.cidr
    application_subnets                = values(module.network.app_subnet_cidrs)
    application_sg_ids                 = module.security.app_security_group_ids
    database_isolation                 = local.isolation
    databases                          = try(module.database[0].services, {})
    logical_database_contract          = try(module.database[0].logical_database_contract, {})
    database_admin_arns                = try(module.database[0].admin_secrets, {})
    database_instances                 = try(module.database[0].instance_ids, {})
    runtime_secret_arns                = { for service, secret in aws_secretsmanager_secret.application : service => secret.arn }
    notification_table_arn             = try(aws_dynamodb_table.notification[0].arn, null)
    notification_auxiliary_instance_id = try(aws_instance.notification_auxiliary[0].id, null)
    notification_auxiliary_volume_id   = try(aws_ebs_volume.notification_auxiliary[0].id, null)
    private_dns                        = local.active_runtime ? { for service in local.runtime_services : service => "${service}.${local.namespace}" } : {}
    ec2_instance_ids                   = {}
    ec2_workloads                      = local.ec2 ? local.runtime_workloads : {}
    ecs_cluster                        = try(aws_ecs_cluster.app[0].name, module.app_cluster.cluster_name)
    ecs_services                       = merge({ for service, config in aws_ecs_service.app : service => config.name }, module.app_cluster.service_names)
    ec2_capacity_provider              = module.app_cluster.capacity_provider_name
    ec2_autoscaling_group              = module.app_cluster.autoscaling_group_name
    interface_endpoints                = { for name, endpoint in aws_vpc_endpoint.interface : name => endpoint.id }
    internal_alb_arn                   = module.load_balancer.arn
    target_group_arns                  = module.load_balancer.target_group_arns
    http_api_id                        = module.api_gateway.api_id
    vpc_link_id                        = module.api_gateway.vpc_link_id
    runtime_ecr_account_id             = local.runtime_account
    runtime_ecr_repository_arns        = [for image in values(local.images) : "arn:aws:ecr:${local.region}:${local.runtime_account}:repository/${image.repository}"]
    bastion                            = try(module.bastion[0], null)
    log_groups                         = { for service, group in aws_cloudwatch_log_group.app : service => group.name }
    parameter_names                    = module.parameters.parameter_names
  }
}
