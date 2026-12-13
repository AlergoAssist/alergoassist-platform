locals {
  gateway                  = local.gateway_alb || local.gateway_nlb
  gateway_nlb              = var.name == "qa" && !local.qa_pages && local.private_nlb_attached && local.settings.http_api != null
  gateway_alb              = local.load_balancer && local.settings.http_api != null
  gateway_alb_port         = local.qa_pages ? 80 : 443
  gateway_endpoint         = local.gateway || local.settings.prepare_http_api_endpoint
  gateway_supported_az_ids = toset(["use1-az1", "use1-az2", "use1-az4", "use1-az5", "use1-az6"])
  gateway_subnets          = local.gateway_nlb ? local.fargate_subnet_ids : [for subnet in aws_subnet.app : subnet.id]
  gateway_az_ids           = local.gateway_nlb ? [for key, subnet in local.subnets : subnet.az if tonumber(key) < local.settings.endpoint_az_count] : local.settings.az_ids
  gateway_tls_server_names = local.gateway_nlb ? local.settings.http_api.nlb_tls_server_names : {}
  gateway_service_ports    = local.gateway_nlb ? { for service, port in local.enabled_service_ports : service => port if contains(keys(local.gateway_tls_server_names), service) } : {}
  credential_routes        = toset(["POST /api/v1/auth/login", "POST /api/v1/auth/refresh"])
  api_route_services = merge([
    for path, config in local.api_paths : {
      for method in concat(config.methods, local.api_preflight_methods) :
      "${method} ${path}" => config.service
    }
  ]...)
}

resource "aws_security_group" "vpc_link" {
  count       = local.gateway ? 1 : 0
  name        = "${local.name}-vpc-link"
  description = local.gateway_nlb ? "API Gateway VPC link egress to the private NLB" : "API Gateway VPC link egress to the internal ALB"
  vpc_id      = aws_vpc.this.id
}

resource "aws_vpc_security_group_egress_rule" "vpc_link_to_alb" {
  count                        = local.gateway_alb ? 1 : 0
  description                  = local.qa_pages ? "Private QA HTTP from the VPC link to the ALB" : "HTTPS from the VPC link to the ALB"
  security_group_id            = aws_security_group.vpc_link[0].id
  referenced_security_group_id = aws_security_group.alb[0].id
  ip_protocol                  = "tcp"
  from_port                    = local.gateway_alb_port
  to_port                      = local.gateway_alb_port
}

resource "aws_vpc_security_group_ingress_rule" "alb_from_vpc_link" {
  count                        = local.gateway_alb ? 1 : 0
  description                  = local.qa_pages ? "Private QA HTTP to the ALB from API Gateway" : "HTTPS to the ALB from API Gateway"
  security_group_id            = aws_security_group.alb[0].id
  referenced_security_group_id = aws_security_group.vpc_link[0].id
  ip_protocol                  = "tcp"
  from_port                    = local.gateway_alb_port
  to_port                      = local.gateway_alb_port
}

resource "aws_vpc_security_group_egress_rule" "vpc_link_to_nlb" {
  for_each                     = local.gateway_service_ports
  description                  = "HTTPS passthrough from the VPC link to ${each.key}"
  security_group_id            = aws_security_group.vpc_link[0].id
  referenced_security_group_id = aws_security_group.discovery[0].id
  ip_protocol                  = "tcp"
  from_port                    = each.value
  to_port                      = each.value
}

resource "aws_vpc_security_group_ingress_rule" "nlb_from_vpc_link" {
  for_each                     = local.gateway_service_ports
  description                  = "HTTPS passthrough to the private NLB from API Gateway"
  security_group_id            = aws_security_group.discovery[0].id
  referenced_security_group_id = aws_security_group.vpc_link[0].id
  ip_protocol                  = "tcp"
  from_port                    = each.value
  to_port                      = each.value
}

resource "aws_apigatewayv2_vpc_link" "app" {
  count              = local.gateway ? 1 : 0
  name               = local.name
  subnet_ids         = local.gateway_subnets
  security_group_ids = [aws_security_group.vpc_link[0].id]
}

resource "aws_apigatewayv2_api" "app" {
  count                        = local.gateway_endpoint ? 1 : 0
  name                         = local.name
  protocol_type                = "HTTP"
  disable_execute_api_endpoint = !try(local.qa_pages_settings.enable_execute_api, false)

  depends_on = [aws_lb_listener_rule.api]
}

output "api_gateway_endpoint" {
  description = "Generated AWS endpoint for the HTTP API, when configured."
  value       = try(aws_apigatewayv2_api.app[0].api_endpoint, null)
}

resource "aws_apigatewayv2_integration" "alb" {
  count                  = local.gateway_alb ? 1 : 0
  api_id                 = aws_apigatewayv2_api.app[0].id
  integration_type       = "HTTP_PROXY"
  integration_method     = "ANY"
  integration_uri        = local.qa_pages ? aws_lb_listener.qa_pages[0].arn : aws_lb_listener.https[0].arn
  connection_type        = "VPC_LINK"
  connection_id          = aws_apigatewayv2_vpc_link.app[0].id
  payload_format_version = "1.0"
  timeout_milliseconds   = 29000

  dynamic "tls_config" {
    for_each = local.qa_pages ? [] : [local.settings.load_balancer.tls_server_name]
    content {
      server_name_to_verify = tls_config.value
    }
  }

  # Keep the original application path, independent of the API stage name.
  request_parameters = { "overwrite:path" = "$request.path" }

  depends_on = [
    aws_vpc_security_group_egress_rule.vpc_link_to_alb,
    aws_vpc_security_group_ingress_rule.alb_from_vpc_link,
  ]
}

resource "aws_apigatewayv2_integration" "nlb" {
  for_each               = local.gateway_service_ports
  api_id                 = aws_apigatewayv2_api.app[0].id
  integration_type       = "HTTP_PROXY"
  integration_method     = "ANY"
  integration_uri        = aws_lb_listener.discovery[each.key].arn
  connection_type        = "VPC_LINK"
  connection_id          = aws_apigatewayv2_vpc_link.app[0].id
  payload_format_version = "1.0"
  timeout_milliseconds   = 29000

  tls_config {
    server_name_to_verify = lookup(local.gateway_tls_server_names, each.key, null)
  }

  # Tomcat requires the HTTP Host and SNI name to select the same TLS bundle.
  request_parameters = {
    "overwrite:path"        = "$request.path"
    "overwrite:header.Host" = lookup(local.gateway_tls_server_names, each.key, "")
  }

  depends_on = [
    aws_vpc_security_group_egress_rule.vpc_link_to_nlb,
    aws_vpc_security_group_ingress_rule.nlb_from_vpc_link,
  ]
}

resource "aws_apigatewayv2_route" "app" {
  for_each  = local.gateway ? local.api_route_services : {}
  api_id    = aws_apigatewayv2_api.app[0].id
  route_key = each.key
  target = local.gateway_nlb ? (
    "integrations/${aws_apigatewayv2_integration.nlb[each.value].id}"
  ) : "integrations/${aws_apigatewayv2_integration.alb[0].id}"
  authorization_type = "NONE" # Spring Security verifies the existing Identity JWT and authorizes each operation.
}

resource "aws_cloudwatch_log_group" "http_api" {
  count             = local.gateway ? 1 : 0
  name              = "/alergoassist/${var.name}/http-api"
  retention_in_days = var.name == "prod" ? 30 : 7
  kms_key_id        = local.settings.log_kms_key_arn
}

resource "aws_apigatewayv2_stage" "app" {
  count       = local.gateway ? 1 : 0
  api_id      = aws_apigatewayv2_api.app[0].id
  name        = local.qa_pages ? "$default" : var.name
  auto_deploy = true

  default_route_settings {
    throttling_rate_limit  = local.settings.http_api.throttling_rate_limit
    throttling_burst_limit = local.settings.http_api.throttling_burst_limit
  }

  dynamic "route_settings" {
    for_each = local.credential_routes
    content {
      route_key              = aws_apigatewayv2_route.app[route_settings.value].route_key
      throttling_rate_limit  = min(5, local.settings.http_api.throttling_rate_limit)
      throttling_burst_limit = min(10, local.settings.http_api.throttling_burst_limit)
    }
  }

  access_log_settings {
    destination_arn = aws_cloudwatch_log_group.http_api[0].arn
    format = jsonencode({
      requestId = "$context.requestId"
      routeKey  = "$context.routeKey"
      status    = "$context.status"
    })
  }
}

resource "aws_apigatewayv2_domain_name" "app" {
  count       = local.gateway_nlb && local.settings.custom_domain != null ? 1 : 0
  domain_name = local.settings.custom_domain.domain_name

  domain_name_configuration {
    certificate_arn = local.settings.custom_domain.certificate_arn
    endpoint_type   = "REGIONAL"
    security_policy = "TLS_1_2"
  }

  mutual_tls_authentication {
    truststore_uri     = local.settings.custom_domain.truststore_uri
    truststore_version = local.settings.custom_domain.truststore_version
  }
}

resource "aws_apigatewayv2_api_mapping" "app" {
  count       = length(aws_apigatewayv2_domain_name.app)
  api_id      = aws_apigatewayv2_api.app[0].id
  domain_name = aws_apigatewayv2_domain_name.app[0].id
  stage       = aws_apigatewayv2_stage.app[0].id
}

output "api_gateway_custom_domain" {
  description = "Regional API Gateway custom-domain target for the external DNS provider."
  value = length(aws_apigatewayv2_domain_name.app) == 1 ? {
    domain_name    = aws_apigatewayv2_domain_name.app[0].domain_name
    target_name    = aws_apigatewayv2_domain_name.app[0].domain_name_configuration[0].target_domain_name
    hosted_zone_id = aws_apigatewayv2_domain_name.app[0].domain_name_configuration[0].hosted_zone_id
  } : null
}
