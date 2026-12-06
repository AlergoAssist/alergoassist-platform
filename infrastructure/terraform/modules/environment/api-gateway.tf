locals {
  gateway                  = local.load_balancer && local.settings.http_api != null
  gateway_endpoint         = local.gateway || local.settings.prepare_http_api_endpoint
  gateway_supported_az_ids = toset(["use1-az1", "use1-az2", "use1-az4", "use1-az5", "use1-az6"])
  api_route_keys = toset(flatten([
    for path, config in local.api_paths : [for method in concat(config.methods, ["OPTIONS"]) : "${method} ${path}"]
  ]))
  credential_routes = toset(["POST /api/v1/auth/login", "POST /api/v1/auth/refresh"])
}

resource "aws_security_group" "vpc_link" {
  count       = local.gateway ? 1 : 0
  name        = "${local.name}-vpc-link"
  description = "API Gateway VPC link egress to the internal ALB"
  vpc_id      = aws_vpc.this.id
}

resource "aws_vpc_security_group_egress_rule" "vpc_link_to_alb" {
  count                        = local.gateway ? 1 : 0
  description                  = "HTTPS from the VPC link to the ALB"
  security_group_id            = aws_security_group.vpc_link[0].id
  referenced_security_group_id = aws_security_group.alb[0].id
  ip_protocol                  = "tcp"
  from_port                    = 443
  to_port                      = 443
}

resource "aws_vpc_security_group_ingress_rule" "alb_from_vpc_link" {
  count                        = local.gateway ? 1 : 0
  description                  = "HTTPS to the ALB from API Gateway"
  security_group_id            = aws_security_group.alb[0].id
  referenced_security_group_id = aws_security_group.vpc_link[0].id
  ip_protocol                  = "tcp"
  from_port                    = 443
  to_port                      = 443
}

resource "aws_apigatewayv2_vpc_link" "app" {
  count              = local.gateway ? 1 : 0
  name               = local.name
  subnet_ids         = [for subnet in aws_subnet.app : subnet.id]
  security_group_ids = [aws_security_group.vpc_link[0].id]
}

resource "aws_apigatewayv2_api" "app" {
  count                        = local.gateway_endpoint ? 1 : 0
  name                         = local.name
  protocol_type                = "HTTP"
  disable_execute_api_endpoint = true
}

output "api_gateway_endpoint" {
  description = "Generated AWS endpoint for the HTTP API, when configured."
  value       = try(aws_apigatewayv2_api.app[0].api_endpoint, null)
}

resource "aws_apigatewayv2_integration" "alb" {
  count                  = local.gateway ? 1 : 0
  api_id                 = aws_apigatewayv2_api.app[0].id
  integration_type       = "HTTP_PROXY"
  integration_method     = "ANY"
  integration_uri        = aws_lb_listener.https[0].arn
  connection_type        = "VPC_LINK"
  connection_id          = aws_apigatewayv2_vpc_link.app[0].id
  payload_format_version = "1.0"
  timeout_milliseconds   = 29000

  tls_config {
    server_name_to_verify = local.settings.load_balancer.tls_server_name
  }

  # Keep the original application path, independent of the API stage name.
  request_parameters = { "overwrite:path" = "$request.path" }

  depends_on = [
    aws_vpc_security_group_egress_rule.vpc_link_to_alb,
    aws_vpc_security_group_ingress_rule.alb_from_vpc_link,
  ]
}

resource "aws_apigatewayv2_route" "app" {
  for_each           = local.gateway ? local.api_route_keys : toset([])
  api_id             = aws_apigatewayv2_api.app[0].id
  route_key          = each.key
  target             = "integrations/${aws_apigatewayv2_integration.alb[0].id}"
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
  name        = var.name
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
