locals {
  load_balancer                   = local.settings.load_balancer != null && (var.name != "qa" || local.settings.qa_mode == "active")
  api_id_pattern                  = "[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}"
  qa_pages_settings               = try(local.settings.load_balancer.qa_pages, null)
  qa_pages                        = local.qa_pages_settings != null
  academic_http_api               = var.name == "qa" && try(local.settings.load_balancer.academic_http_api, false)
  http_ingress                    = local.qa_pages || local.academic_http_api
  qa_alb_discovery                = try(local.qa_pages_settings.use_alb_discovery, false)
  internal_alb_discovery_settings = try(local.settings.load_balancer.internal_alb_discovery, null)
  internal_alb_discovery          = var.name == "qa" && local.internal_alb_discovery_settings != null
  listener_ports                  = local.internal_alb_discovery && contains(local.runtime_services, "notification") ? { notification = 8086 } : {}

  alb_probe_paths = {
    identity     = "/api/v1/permissions"
    patient      = "/api/v1/patients"
    appointment  = "/api/v1/appointments"
    notification = "/api/v1/notifications"
    consultation = "/ready"
  }
  alb_probe_matchers = {
    identity     = "401"
    patient      = "401"
    appointment  = "401"
    notification = "401"
    consultation = "200"
  }

  api_preflight_methods = local.qa_pages ? [] : ["OPTIONS"]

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
    } : {}, local.settings.consultation_deployable ? {
    "/grpc/consultation/{proxy+}" = { service = "consultation", methods = ["POST"] }
    } : {}, local.notification_runtime_enabled ? {
    "/api/v1/notifications"                             = { service = "notification", methods = ["GET"] }
    "/api/v1/notifications/{id}"                        = { service = "notification", methods = ["GET"] }
    "/api/v1/notifications/{id}/read"                   = { service = "notification", methods = ["PATCH"] }
    "/api/v1/notifications/read-all"                    = { service = "notification", methods = ["PATCH"] }
    "/api/v1/notifications/unread-count"                = { service = "notification", methods = ["GET"] }
    "/api/v1/notifications/admin/deliveries"            = { service = "notification", methods = ["GET"] }
    "/api/v1/notifications/admin/deliveries/{id}"       = { service = "notification", methods = ["GET"] }
    "/api/v1/notifications/admin/deliveries/{id}/retry" = { service = "notification", methods = ["POST"] }
  } : {})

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

module "load_balancer" {
  source = "../load-balancer"

  name                   = local.name
  environment_name       = var.name
  vpc_id                 = local.vpc_id
  subnet_ids             = [for subnet in local.app_subnets : subnet.id]
  app_security_group_ids = local.app_security_group_ids
  ingress_ports = local.internal_alb_discovery ? {
    for service, port in local.ingress_ports : service => port if contains(local.runtime_services, service)
  } : local.ingress_ports
  listener_ports                      = local.listener_ports
  enabled                             = local.load_balancer
  qa_pages                            = local.http_ingress
  academic_http_api                   = local.academic_http_api
  internal_alb_discovery              = local.internal_alb_discovery
  internal_discovery_services         = local.runtime_services
  internal_discovery_certificate_arns = try(local.internal_alb_discovery_settings.certificate_arns, {})
  qa_pages_origin_secret              = var.qa_pages_origin_secret
  certificate_arn                     = try(local.settings.load_balancer.certificate_arn, null)
  qa_discovery_certificate_arns       = try(local.qa_pages_settings.discovery_certificate_arns, {})
  api_paths                           = local.api_paths
  api_regex_paths                     = local.api_regex_paths
  api_preflight_methods               = local.api_preflight_methods
  health_check_paths                  = local.alb_probe_paths
  health_check_matchers               = local.alb_probe_matchers
}
