terraform {
  required_version = ">= 1.10, < 2.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = ">= 6.0, < 7.0"
    }
  }
}

variable "name" { type = string }
variable "environment_name" { type = string }
variable "vpc_id" { type = string }
variable "gateway_endpoint" { type = bool }
variable "gateway_alb" { type = bool }
variable "gateway_nlb" { type = bool }
variable "qa_pages" { type = bool }
variable "qa_pages_execute_api" { type = bool }
variable "subnet_ids" { type = list(string) }
variable "alb_security_group_id" {
  type     = string
  nullable = true
}
variable "alb_https_listener_arn" {
  type     = string
  nullable = true
}
variable "alb_qa_pages_listener_arn" {
  type     = string
  nullable = true
}
variable "nlb_security_group_id" {
  type     = string
  nullable = true
}
variable "nlb_listener_arns" {
  type    = map(string)
  default = {}
}
variable "gateway_service_ports" {
  type    = map(number)
  default = {}
}
variable "api_route_services" { type = map(string) }
variable "tls_server_name" {
  type     = string
  nullable = true
}
variable "nlb_tls_server_names" {
  type    = map(string)
  default = {}
}
variable "throttling_rate_limit" { type = number }
variable "throttling_burst_limit" { type = number }
variable "log_kms_key_arn" {
  type     = string
  nullable = true
}
variable "custom_domain" {
  type = object({
    domain_name        = string
    certificate_arn    = string
    truststore_uri     = string
    truststore_version = string
  })
  nullable = true
}

locals {
  gateway           = var.gateway_alb || var.gateway_nlb
  credential_routes = toset(["POST /api/v1/auth/login", "POST /api/v1/auth/refresh"])
}

resource "aws_security_group" "vpc_link" {
  count       = local.gateway ? 1 : 0
  name        = "${var.name}-vpc-link"
  description = var.gateway_nlb ? "API Gateway VPC link egress to the private NLB" : "API Gateway VPC link egress to the internal ALB"
  vpc_id      = var.vpc_id
}

resource "aws_vpc_security_group_egress_rule" "vpc_link_to_alb" {
  count                        = var.gateway_alb ? 1 : 0
  description                  = var.qa_pages ? "Private QA HTTP from the VPC link to the ALB" : "HTTPS from the VPC link to the ALB"
  security_group_id            = aws_security_group.vpc_link[0].id
  referenced_security_group_id = var.alb_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = var.qa_pages ? 80 : 443
  to_port                      = var.qa_pages ? 80 : 443
}

resource "aws_vpc_security_group_ingress_rule" "alb_from_vpc_link" {
  count                        = var.gateway_alb ? 1 : 0
  description                  = var.qa_pages ? "Private QA HTTP to the ALB from API Gateway" : "HTTPS to the ALB from API Gateway"
  security_group_id            = var.alb_security_group_id
  referenced_security_group_id = aws_security_group.vpc_link[0].id
  ip_protocol                  = "tcp"
  from_port                    = var.qa_pages ? 80 : 443
  to_port                      = var.qa_pages ? 80 : 443
}

resource "aws_vpc_security_group_egress_rule" "vpc_link_to_nlb" {
  for_each                     = var.gateway_service_ports
  description                  = "HTTPS passthrough from the VPC link to ${each.key}"
  security_group_id            = aws_security_group.vpc_link[0].id
  referenced_security_group_id = var.nlb_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = each.value
  to_port                      = each.value
}

resource "aws_vpc_security_group_ingress_rule" "nlb_from_vpc_link" {
  for_each                     = var.gateway_service_ports
  description                  = "HTTPS passthrough to the private NLB from API Gateway"
  security_group_id            = var.nlb_security_group_id
  referenced_security_group_id = aws_security_group.vpc_link[0].id
  ip_protocol                  = "tcp"
  from_port                    = each.value
  to_port                      = each.value
}

resource "aws_apigatewayv2_vpc_link" "app" {
  count              = local.gateway ? 1 : 0
  name               = var.name
  subnet_ids         = var.subnet_ids
  security_group_ids = [aws_security_group.vpc_link[0].id]
}

resource "aws_apigatewayv2_api" "app" {
  count                        = var.gateway_endpoint ? 1 : 0
  name                         = var.name
  protocol_type                = "HTTP"
  disable_execute_api_endpoint = !var.qa_pages_execute_api
}

resource "aws_apigatewayv2_integration" "alb" {
  count                  = var.gateway_alb ? 1 : 0
  api_id                 = aws_apigatewayv2_api.app[0].id
  integration_type       = "HTTP_PROXY"
  integration_method     = "ANY"
  integration_uri        = var.qa_pages ? var.alb_qa_pages_listener_arn : var.alb_https_listener_arn
  connection_type        = "VPC_LINK"
  connection_id          = aws_apigatewayv2_vpc_link.app[0].id
  payload_format_version = "1.0"
  timeout_milliseconds   = 29000

  dynamic "tls_config" {
    for_each = var.qa_pages ? [] : [var.tls_server_name]
    content { server_name_to_verify = tls_config.value }
  }

  request_parameters = { "overwrite:path" = "$request.path" }

  depends_on = [
    aws_vpc_security_group_egress_rule.vpc_link_to_alb,
    aws_vpc_security_group_ingress_rule.alb_from_vpc_link,
  ]
}

resource "aws_apigatewayv2_integration" "nlb" {
  for_each               = var.gateway_service_ports
  api_id                 = aws_apigatewayv2_api.app[0].id
  integration_type       = "HTTP_PROXY"
  integration_method     = "ANY"
  integration_uri        = var.nlb_listener_arns[each.key]
  connection_type        = "VPC_LINK"
  connection_id          = aws_apigatewayv2_vpc_link.app[0].id
  payload_format_version = "1.0"
  timeout_milliseconds   = 29000

  tls_config { server_name_to_verify = var.nlb_tls_server_names[each.key] }
  request_parameters = {
    "overwrite:path"        = "$request.path"
    "overwrite:header.Host" = var.nlb_tls_server_names[each.key]
  }

  depends_on = [
    aws_vpc_security_group_egress_rule.vpc_link_to_nlb,
    aws_vpc_security_group_ingress_rule.nlb_from_vpc_link,
  ]
}

resource "aws_apigatewayv2_route" "app" {
  for_each  = local.gateway ? var.api_route_services : {}
  api_id    = aws_apigatewayv2_api.app[0].id
  route_key = each.key
  target = var.gateway_nlb ? (
    "integrations/${aws_apigatewayv2_integration.nlb[each.value].id}"
  ) : "integrations/${aws_apigatewayv2_integration.alb[0].id}"
  authorization_type = "NONE"
}

resource "aws_cloudwatch_log_group" "http_api" {
  count             = local.gateway ? 1 : 0
  name              = "/alergoassist/${var.environment_name}/http-api"
  retention_in_days = var.environment_name == "prod" ? 30 : 7
  kms_key_id        = var.log_kms_key_arn
}

resource "aws_apigatewayv2_stage" "app" {
  count       = local.gateway ? 1 : 0
  api_id      = aws_apigatewayv2_api.app[0].id
  name        = var.qa_pages ? "$default" : var.environment_name
  auto_deploy = true

  default_route_settings {
    throttling_rate_limit  = var.throttling_rate_limit
    throttling_burst_limit = var.throttling_burst_limit
  }

  dynamic "route_settings" {
    for_each = local.credential_routes
    content {
      route_key              = aws_apigatewayv2_route.app[route_settings.value].route_key
      throttling_rate_limit  = min(5, var.throttling_rate_limit)
      throttling_burst_limit = min(10, var.throttling_burst_limit)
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
  count       = var.gateway_nlb && var.custom_domain != null ? 1 : 0
  domain_name = var.custom_domain.domain_name

  domain_name_configuration {
    certificate_arn = var.custom_domain.certificate_arn
    endpoint_type   = "REGIONAL"
    security_policy = "TLS_1_2"
  }

  mutual_tls_authentication {
    truststore_uri     = var.custom_domain.truststore_uri
    truststore_version = var.custom_domain.truststore_version
  }
}

resource "aws_apigatewayv2_api_mapping" "app" {
  count       = length(aws_apigatewayv2_domain_name.app)
  api_id      = aws_apigatewayv2_api.app[0].id
  domain_name = aws_apigatewayv2_domain_name.app[0].id
  stage       = aws_apigatewayv2_stage.app[0].id
}

output "security_group_id" { value = try(aws_security_group.vpc_link[0].id, null) }
output "endpoint" { value = try(aws_apigatewayv2_api.app[0].api_endpoint, null) }
output "custom_domain" {
  value = length(aws_apigatewayv2_domain_name.app) == 1 ? {
    domain_name    = aws_apigatewayv2_domain_name.app[0].domain_name
    target_name    = aws_apigatewayv2_domain_name.app[0].domain_name_configuration[0].target_domain_name
    hosted_zone_id = aws_apigatewayv2_domain_name.app[0].domain_name_configuration[0].hosted_zone_id
  } : null
}
output "api_id" { value = try(aws_apigatewayv2_api.app[0].id, null) }
output "vpc_link_id" { value = try(aws_apigatewayv2_vpc_link.app[0].id, null) }

output "resources" {
  value = {
    security_group     = aws_security_group.vpc_link
    vpc_link           = aws_apigatewayv2_vpc_link.app
    api                = aws_apigatewayv2_api.app
    alb_integrations   = aws_apigatewayv2_integration.alb
    nlb_integrations   = aws_apigatewayv2_integration.nlb
    routes             = aws_apigatewayv2_route.app
    http_api_log_group = aws_cloudwatch_log_group.http_api
    stage              = aws_apigatewayv2_stage.app
    domain             = aws_apigatewayv2_domain_name.app
    api_mapping        = aws_apigatewayv2_api_mapping.app
    alb_egress_rules   = aws_vpc_security_group_egress_rule.vpc_link_to_alb
    alb_ingress_rules  = aws_vpc_security_group_ingress_rule.alb_from_vpc_link
    nlb_egress_rules   = aws_vpc_security_group_egress_rule.vpc_link_to_nlb
    nlb_ingress_rules  = aws_vpc_security_group_ingress_rule.nlb_from_vpc_link
  }
}
