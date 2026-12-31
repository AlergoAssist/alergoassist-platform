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
variable "subnet_ids" { type = list(string) }
variable "app_security_group_ids" { type = map(string) }
variable "ingress_ports" { type = map(number) }
variable "listener_ports" {
  type    = map(number)
  default = {}
}
variable "enabled" { type = bool }
variable "qa_pages" { type = bool }
variable "academic_http_api" {
  type    = bool
  default = false
}
variable "internal_alb_discovery" { type = bool }
variable "internal_discovery_certificate_arns" { type = map(string) }
variable "internal_discovery_services" { type = set(string) }
variable "qa_pages_origin_secret" {
  type      = string
  sensitive = true
  nullable  = true
}
variable "certificate_arn" {
  type     = string
  nullable = true
}
variable "qa_discovery_certificate_arns" {
  type    = map(string)
  default = {}
}
variable "api_paths" { type = map(object({ service = string, methods = list(string) })) }
variable "api_regex_paths" { type = map(string) }
variable "api_preflight_methods" { type = list(string) }

resource "aws_security_group" "alb" {
  count       = var.enabled ? 1 : 0
  name        = "${var.name}-alb"
  description = "Internal HTTPS load balancer"
  vpc_id      = var.vpc_id
}

resource "aws_vpc_security_group_egress_rule" "alb_to_app" {
  for_each                     = var.enabled ? var.ingress_ports : {}
  description                  = "ALB HTTPS and health checks to ${each.key}"
  security_group_id            = aws_security_group.alb[0].id
  referenced_security_group_id = var.app_security_group_ids[each.key]
  ip_protocol                  = "tcp"
  from_port                    = each.value
  to_port                      = each.value
}

resource "aws_vpc_security_group_ingress_rule" "app_from_alb" {
  for_each                     = var.enabled ? var.ingress_ports : {}
  description                  = "HTTPS from the internal ALB to ${each.key}"
  security_group_id            = var.app_security_group_ids[each.key]
  referenced_security_group_id = aws_security_group.alb[0].id
  ip_protocol                  = "tcp"
  from_port                    = each.value
  to_port                      = each.value
}

resource "aws_lb" "app" {
  count                      = var.enabled ? 1 : 0
  name                       = var.name
  internal                   = true
  load_balancer_type         = "application"
  subnets                    = var.subnet_ids
  security_groups            = [aws_security_group.alb[0].id]
  drop_invalid_header_fields = true
  desync_mitigation_mode     = var.qa_pages || var.academic_http_api ? "defensive" : "strictest"
}

resource "aws_lb_target_group" "app" {
  for_each             = var.enabled ? var.ingress_ports : {}
  name                 = "${var.name}-${each.key}"
  port                 = each.value
  protocol             = each.key == "consultation" ? "HTTP" : "HTTPS"
  target_type          = "ip"
  vpc_id               = var.vpc_id
  deregistration_delay = 30

  health_check {
    protocol            = each.key == "consultation" ? "HTTP" : "HTTPS"
    path                = var.health_check_paths[each.key]
    matcher             = var.health_check_matchers[each.key]
    interval            = var.environment_name == "qa" && each.key == "identity" ? 15 : 60
    timeout             = 5
    healthy_threshold   = 2
    unhealthy_threshold = 2
  }
}

variable "health_check_paths" { type = map(string) }
variable "health_check_matchers" { type = map(string) }

resource "aws_lb_listener" "https" {
  count             = var.enabled && !var.qa_pages && !var.academic_http_api && !var.internal_alb_discovery ? 1 : 0
  load_balancer_arn = aws_lb.app[0].arn
  port              = 443
  protocol          = "HTTPS"
  ssl_policy        = "ELBSecurityPolicy-TLS13-1-2-2021-06"
  certificate_arn   = var.certificate_arn

  default_action {
    type = "fixed-response"
    fixed_response {
      content_type = "text/plain"
      status_code  = "404"
    }
  }
}

resource "aws_lb_listener" "qa_pages" {
  count             = var.enabled && (var.qa_pages || var.academic_http_api) ? 1 : 0
  load_balancer_arn = aws_lb.app[0].arn
  port              = 80
  protocol          = "HTTP"

  default_action {
    type = "fixed-response"
    fixed_response {
      content_type = "application/json"
      message_body = jsonencode({ status = 403, title = "Forbidden" })
      status_code  = "403"
    }
  }
}

resource "aws_lb_listener" "qa_discovery" {
  for_each          = var.enabled && var.qa_pages && !var.academic_http_api ? merge(var.ingress_ports, var.listener_ports) : {}
  load_balancer_arn = aws_lb.app[0].arn
  port              = each.value
  protocol          = "HTTPS"
  ssl_policy        = "ELBSecurityPolicy-TLS13-1-2-2021-06"
  certificate_arn   = lookup(var.qa_discovery_certificate_arns, each.key, null)

  default_action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.app[each.key].arn
  }
}

resource "aws_lb_listener" "internal_discovery" {
  for_each          = var.enabled && var.internal_alb_discovery ? { for service, port in merge(var.ingress_ports, var.listener_ports) : service => port if contains(var.internal_discovery_services, service) } : {}
  load_balancer_arn = aws_lb.app[0].arn
  port              = each.value
  protocol          = "HTTPS"
  ssl_policy        = "ELBSecurityPolicy-TLS13-1-2-2021-06"
  certificate_arn   = var.internal_discovery_certificate_arns[each.key]

  default_action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.app[each.key].arn
  }
}

resource "aws_lb_listener_rule" "api" {
  for_each     = var.enabled && (!var.internal_alb_discovery || var.academic_http_api) && (!var.qa_pages || var.academic_http_api || nonsensitive(var.qa_pages_origin_secret != null)) ? var.api_paths : {}
  listener_arn = var.qa_pages || var.academic_http_api ? aws_lb_listener.qa_pages[0].arn : aws_lb_listener.https[0].arn

  action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.app[each.value.service].arn
  }

  condition {
    http_request_method { values = concat(each.value.methods, var.api_preflight_methods) }
  }

  condition {
    path_pattern { regex_values = ["^${var.api_regex_paths[each.key]}$"] }
  }

  dynamic "condition" {
    for_each = var.qa_pages && !var.academic_http_api ? [1] : []
    content {
      http_header {
        http_header_name = "X-Alergoassist-Origin"
        values           = [var.qa_pages_origin_secret]
      }
    }
  }
}

output "security_group_id" { value = try(aws_security_group.alb[0].id, null) }
output "arn" { value = try(aws_lb.app[0].arn, null) }
output "dns_name" { value = try(aws_lb.app[0].dns_name, null) }
output "zone_id" { value = try(aws_lb.app[0].zone_id, null) }
output "target_group_arns" { value = { for service, group in aws_lb_target_group.app : service => group.arn } }
output "https_listener_arn" { value = try(aws_lb_listener.https[0].arn, null) }
output "qa_pages_listener_arn" { value = try(aws_lb_listener.qa_pages[0].arn, null) }
output "internal_discovery_listener_arns" { value = { for service, listener in aws_lb_listener.internal_discovery : service => listener.arn } }

output "resources" {
  value = {
    security_group               = aws_security_group.alb
    egress_rules                 = aws_vpc_security_group_egress_rule.alb_to_app
    ingress_rules                = aws_vpc_security_group_ingress_rule.app_from_alb
    alb                          = aws_lb.app
    target_groups                = aws_lb_target_group.app
    https_listener               = aws_lb_listener.https
    qa_pages_listener            = aws_lb_listener.qa_pages
    qa_discovery_listeners       = aws_lb_listener.qa_discovery
    internal_discovery_listeners = aws_lb_listener.internal_discovery
    listener_rules               = aws_lb_listener_rule.api
  }
}
