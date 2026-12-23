locals {
  load_balancer     = local.settings.load_balancer != null
  api_id_pattern    = "[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}"
  qa_pages_settings = try(local.settings.load_balancer.qa_pages, null)
  qa_pages          = local.qa_pages_settings != null
  qa_alb_discovery  = try(local.qa_pages_settings.use_alb_discovery, false)

  # The probes use the existing HTTPS API ports. ECS separately checks application health on loopback.
  alb_probe_paths = {
    identity     = "/api/v1/permissions"
    patient      = "/api/v1/patients"
    appointment  = "/api/v1/appointments"
    consultation = "/ready"
  }
  alb_probe_matchers = {
    identity     = "401"
    patient      = "401"
    appointment  = "401"
    consultation = "200"
  }

  # QA Pages uses same-origin requests. The other profiles leave preflight to Spring.
  api_preflight_methods = local.qa_pages ? [] : ["OPTIONS"]

  # One allowlist for both layers.
  api_paths = merge({
    "/api/v1/auth/login"                = { service = "identity", methods = ["POST"] }
    "/api/v1/auth/refresh"              = { service = "identity", methods = ["POST"] }
    "/api/v1/auth/logout"               = { service = "identity", methods = ["POST"] }
    "/api/v1/auth/logout-all"           = { service = "identity", methods = ["POST"] }
    "/api/v1/auth/me"                   = { service = "identity", methods = ["GET"] }
    "/api/v1/users"                     = { service = "identity", methods = ["GET", "POST"] }
    "/api/v1/users/active-directory"    = { service = "identity", methods = ["POST"] }
    "/api/v1/users/doctors"             = { service = "identity", methods = ["GET"] }
    "/api/v1/users/me/password"         = { service = "identity", methods = ["PUT"] }
    "/api/v1/users/{id}"                = { service = "identity", methods = ["GET", "PUT"] }
    "/api/v1/users/{id}/status"         = { service = "identity", methods = ["PATCH"] }
    "/api/v1/users/{id}/roles"          = { service = "identity", methods = ["PUT"] }
    "/api/v1/roles"                     = { service = "identity", methods = ["GET"] }
    "/api/v1/roles/{id}"                = { service = "identity", methods = ["GET"] }
    "/api/v1/permissions"               = { service = "identity", methods = ["GET"] }
    "/api/v1/patients"                  = { service = "patient", methods = ["GET", "POST"] }
    "/api/v1/patients/{id}"             = { service = "patient", methods = ["GET", "PUT"] }
    "/api/v1/patients/{id}/status"      = { service = "patient", methods = ["PATCH"] }
    "/api/v1/patients/{id}/assignment"  = { service = "patient", methods = ["PUT"] }
    "/api/v1/patients/{id}/assignments" = { service = "patient", methods = ["GET"] }
    }, local.appointment_enabled ? {
    "/api/v1/appointments"                                               = { service = "appointment", methods = ["GET", "POST"] }
    "/api/v1/appointments/{appointmentId}"                               = { service = "appointment", methods = ["GET", "PUT"] }
    "/api/v1/appointments/{appointmentId}/availability"                  = { service = "appointment", methods = ["GET"] }
    "/api/v1/appointments/{appointmentId}/patient"                       = { service = "appointment", methods = ["GET"] }
    "/api/v1/appointments/{appointmentId}/history"                       = { service = "appointment", methods = ["GET"] }
    "/api/v1/appointments/{appointmentId}/status"                        = { service = "appointment", methods = ["PATCH"] }
    "/api/v1/appointments/availability"                                  = { service = "appointment", methods = ["GET"] }
    "/api/v1/appointments/patients"                                      = { service = "appointment", methods = ["GET"] }
    "/api/v1/appointments/schedules/{doctorId}"                          = { service = "appointment", methods = ["GET", "PUT"] }
    "/api/v1/appointments/schedules/{doctorId}/exceptions"               = { service = "appointment", methods = ["POST"] }
    "/api/v1/appointments/schedules/{doctorId}/exceptions/{exceptionId}" = { service = "appointment", methods = ["PUT"] }
    } : {}, local.consultation_enabled ? {
    "/grpc/consultation/{proxy+}" = { service = "consultation", methods = ["POST"] }
  } : {})

  # ALB limits regex path conditions to 128 characters. Keep the strict UUID
  # expression everywhere except the longest Appointment route; the service
  # still validates both identifiers before handling the request.
  api_regex_paths = {
    for path, config in local.api_paths : path => replace(
      replace(
        replace(
          replace(
            replace(
              path,
              "{id}",
              path == "/api/v1/appointments/schedules/{doctorId}/exceptions/{exceptionId}" ? "[^/]+" : local.api_id_pattern
            ),
            "{appointmentId}",
            path == "/api/v1/appointments/schedules/{doctorId}/exceptions/{exceptionId}" ? "[^/]+" : local.api_id_pattern
          ),
          "{doctorId}",
          path == "/api/v1/appointments/schedules/{doctorId}/exceptions/{exceptionId}" ? "[^/]+" : local.api_id_pattern
        ),
        "{exceptionId}",
        path == "/api/v1/appointments/schedules/{doctorId}/exceptions/{exceptionId}" ? "[^/]+" : local.api_id_pattern
      ),
      "{proxy+}",
      ".+"
    )
  }
}

resource "aws_security_group" "alb" {
  count       = local.load_balancer ? 1 : 0
  name        = "${local.name}-alb"
  description = "Internal HTTPS load balancer"
  vpc_id      = local.vpc_id
}

resource "aws_vpc_security_group_egress_rule" "alb_to_app" {
  for_each                     = local.load_balancer ? local.ingress_ports : {}
  description                  = "ALB HTTPS and health checks to ${each.key}"
  security_group_id            = aws_security_group.alb[0].id
  referenced_security_group_id = local.app_security_group_ids[each.key]
  ip_protocol                  = "tcp"
  from_port                    = each.value
  to_port                      = each.value
}

resource "aws_vpc_security_group_ingress_rule" "app_from_alb" {
  for_each                     = local.load_balancer ? local.ingress_ports : {}
  description                  = "HTTPS from the internal ALB to ${each.key}"
  security_group_id            = local.app_security_group_ids[each.key]
  referenced_security_group_id = aws_security_group.alb[0].id
  ip_protocol                  = "tcp"
  from_port                    = each.value
  to_port                      = each.value
}

resource "aws_lb" "app" {
  count                      = local.load_balancer ? 1 : 0
  name                       = local.name
  internal                   = true
  load_balancer_type         = "application"
  subnets                    = [for subnet in local.app_subnets : subnet.id]
  security_groups            = [aws_security_group.alb[0].id]
  drop_invalid_header_fields = true
  desync_mitigation_mode     = local.qa_pages ? "defensive" : "strictest"
}

resource "aws_lb_target_group" "app" {
  for_each             = local.load_balancer ? local.ingress_ports : {}
  name                 = "${local.name}-${each.key}"
  port                 = each.value
  protocol             = each.key == "consultation" ? "HTTP" : "HTTPS"
  target_type          = "ip"
  vpc_id               = local.vpc_id
  deregistration_delay = 30

  health_check {
    protocol            = each.key == "consultation" ? "HTTP" : "HTTPS"
    path                = local.alb_probe_paths[each.key]
    matcher             = local.alb_probe_matchers[each.key]
    interval            = var.name == "qa" && each.key == "identity" ? 15 : 60
    timeout             = 5
    healthy_threshold   = 2
    unhealthy_threshold = 2
  }
}

resource "aws_lb_listener" "https" {
  count             = local.load_balancer && !local.qa_pages ? 1 : 0
  load_balancer_arn = aws_lb.app[0].arn
  port              = 443
  protocol          = "HTTPS"
  ssl_policy        = "ELBSecurityPolicy-TLS13-1-2-2021-06"
  certificate_arn   = local.settings.load_balancer.certificate_arn

  default_action {
    type = "fixed-response"
    fixed_response {
      content_type = "text/plain"
      status_code  = "404"
    }
  }
}

resource "aws_lb_listener" "qa_pages" {
  count             = local.qa_pages ? 1 : 0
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
  for_each          = local.qa_pages ? local.ingress_ports : {}
  load_balancer_arn = aws_lb.app[0].arn
  port              = each.value
  protocol          = "HTTPS"
  ssl_policy        = "ELBSecurityPolicy-TLS13-1-2-2021-06"
  certificate_arn   = lookup(local.qa_pages_settings.discovery_certificate_arns, each.key, null)

  default_action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.app[each.key].arn
  }
}

resource "aws_lb_listener_rule" "api" {
  for_each     = local.load_balancer && (!local.qa_pages || nonsensitive(var.qa_pages_origin_secret != null)) ? local.api_paths : {}
  listener_arn = local.qa_pages ? aws_lb_listener.qa_pages[0].arn : aws_lb_listener.https[0].arn

  action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.app[each.value.service].arn
  }

  condition {
    http_request_method {
      values = concat(each.value.methods, local.api_preflight_methods)
    }
  }

  condition {
    path_pattern {
      regex_values = ["^${local.api_regex_paths[each.key]}$"]
    }
  }

  dynamic "condition" {
    for_each = local.qa_pages ? [1] : []
    content {
      http_header {
        http_header_name = "X-Alergoassist-Origin"
        values           = [var.qa_pages_origin_secret]
      }
    }
  }
}
