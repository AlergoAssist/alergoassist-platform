locals {
  gateway                  = local.gateway_alb || local.gateway_nlb
  gateway_nlb              = var.name == "qa" && !local.http_ingress && local.private_nlb_attached && local.settings.http_api != null
  gateway_alb              = local.load_balancer && local.settings.http_api != null
  gateway_endpoint         = local.gateway || local.settings.prepare_http_api_endpoint
  gateway_supported_az_ids = toset(["use1-az1", "use1-az2", "use1-az4", "use1-az5", "use1-az6"])
  gateway_subnets          = local.gateway_nlb ? local.fargate_subnet_ids : [for subnet in local.app_subnets : subnet.id]
  gateway_az_ids           = local.gateway_nlb ? [for key, subnet in local.subnets : subnet.az if tonumber(key) < local.settings.endpoint_az_count] : local.settings.az_ids
  gateway_tls_server_names = local.gateway_nlb ? local.settings.http_api.nlb_tls_server_names : {}
  gateway_service_ports    = local.gateway_nlb ? { for service, port in local.enabled_service_ports : service => port if contains(keys(local.gateway_tls_server_names), service) } : {}
  api_route_services = merge([
    for path, config in local.api_paths : {
      for method in concat(config.methods, local.api_preflight_methods) :
      "${method} ${path}" => config.service
    }
  ]...)
}

module "api_gateway" {
  source = "../api-gateway"

  name                      = local.name
  environment_name          = var.name
  vpc_id                    = local.vpc_id
  gateway_endpoint          = local.gateway_endpoint
  gateway_alb               = local.gateway_alb
  gateway_nlb               = local.gateway_nlb
  qa_pages                  = local.http_ingress
  qa_pages_execute_api      = local.academic_http_api || try(local.qa_pages_settings.enable_execute_api, false)
  subnet_ids                = local.gateway_subnets
  alb_security_group_id     = module.load_balancer.security_group_id
  alb_https_listener_arn    = module.load_balancer.https_listener_arn
  alb_qa_pages_listener_arn = module.load_balancer.qa_pages_listener_arn
  nlb_security_group_id     = try(aws_security_group.discovery[0].id, null)
  nlb_listener_arns         = { for service, listener in aws_lb_listener.discovery : service => listener.arn }
  gateway_service_ports     = local.gateway_service_ports
  api_route_services        = local.api_route_services
  tls_server_name           = try(local.settings.load_balancer.tls_server_name, null)
  nlb_tls_server_names      = local.gateway_tls_server_names
  throttling_rate_limit     = try(local.settings.http_api.throttling_rate_limit, 25)
  throttling_burst_limit    = try(local.settings.http_api.throttling_burst_limit, 50)
  log_kms_key_arn           = local.settings.log_kms_key_arn
  custom_domain             = local.settings.custom_domain
}

output "api_gateway_endpoint" {
  description = "Generated AWS endpoint for the HTTP API, when configured."
  value       = module.api_gateway.endpoint
}

output "api_gateway_custom_domain" {
  description = "Regional API Gateway custom-domain target for the external DNS provider."
  value       = module.api_gateway.custom_domain
}
