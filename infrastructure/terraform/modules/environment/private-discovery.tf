locals {
  private_nlb_discovery = local.fargate && local.settings.private_nlb_discovery
  private_nlb_present   = local.private_nlb_discovery && local.settings.private_nlb_state != "removed"
  private_nlb_attached  = local.private_nlb_present && local.settings.private_nlb_state == "attached"
  cloud_map             = local.active_runtime && !local.private_nlb_discovery && !local.internal_alb_discovery
  fargate_subnet_ids    = [for key, subnet in local.app_subnets : subnet.id if var.name == "prod" || tonumber(key) < local.settings.endpoint_az_count]

  enabled_service_ports = {
    for service, port in local.ports : service => port
    if contains(local.services, service) && (!local.internal_alb_discovery || contains(local.runtime_services, service))
  }
  alb_bastion_ports = local.internal_alb_discovery ? merge(
    local.enabled_service_ports,
    contains(keys(local.enabled_service_ports), "notification") ? { notification = 8086 } : {},
  ) : local.enabled_service_ports

  alb_dependencies = {
    appointment = {
      identity = local.ports.identity
      patient  = local.ports.patient
    }
    consultation = {
      appointment = local.ports.appointment
    }
    notification = {
      identity = local.ports.identity
      patient  = local.ports.patient
    }
  }

  alb_dependency_rules = {
    for rule in flatten([
      for client, dependencies in local.alb_dependencies : [
        for target, port in dependencies : {
          client = client
          target = target
          port   = port
        }
      ]
    ]) : "${rule.client}/${rule.target}" => rule
    if local.load_balancer && (local.qa_pages || local.internal_alb_discovery) && contains(local.runtime_services, rule.client) && contains(local.runtime_services, rule.target)
  }
}

resource "aws_security_group" "discovery" {
  count       = local.private_nlb_present ? 1 : 0
  name        = "${local.name}-discovery"
  description = "Private TLS passthrough for QA Fargate"
  vpc_id      = local.vpc_id
}

resource "aws_vpc_security_group_ingress_rule" "discovery_from_patient" {
  count                        = local.private_nlb_present ? 1 : 0
  description                  = "Patient HTTPS requests to Identity via the private NLB"
  security_group_id            = aws_security_group.discovery[0].id
  referenced_security_group_id = local.app_security_group_ids["patient"]
  ip_protocol                  = "tcp"
  from_port                    = local.ports.identity
  to_port                      = local.ports.identity
}

resource "aws_vpc_security_group_egress_rule" "patient_to_discovery" {
  count                        = local.private_nlb_present ? 1 : 0
  description                  = "Patient HTTPS requests to the private NLB"
  security_group_id            = local.app_security_group_ids["patient"]
  referenced_security_group_id = aws_security_group.discovery[0].id
  ip_protocol                  = "tcp"
  from_port                    = local.ports.identity
  to_port                      = local.ports.identity
}

resource "aws_vpc_security_group_ingress_rule" "discovery_from_bastion" {
  for_each          = local.private_nlb_present && local.settings.bastion_ip != null ? local.enabled_service_ports : {}
  description       = "HTTPS to ${each.key} from the approved Shared Bastion"
  security_group_id = aws_security_group.discovery[0].id
  cidr_ipv4         = "${local.settings.bastion_ip}/32"
  ip_protocol       = "tcp"
  from_port         = each.value
  to_port           = each.value
}

resource "aws_vpc_security_group_ingress_rule" "alb_from_patient" {
  count                        = local.load_balancer && (local.qa_pages || local.internal_alb_discovery) ? 1 : 0
  description                  = "Patient HTTPS to the private Identity listener"
  security_group_id            = module.load_balancer.security_group_id
  referenced_security_group_id = local.app_security_group_ids["patient"]
  ip_protocol                  = "tcp"
  from_port                    = local.ports.identity
  to_port                      = local.ports.identity
}

resource "aws_vpc_security_group_egress_rule" "patient_to_alb" {
  count                        = local.load_balancer && (local.qa_pages || local.internal_alb_discovery) ? 1 : 0
  description                  = "Patient HTTPS to the private Identity listener"
  security_group_id            = local.app_security_group_ids["patient"]
  referenced_security_group_id = module.load_balancer.security_group_id
  ip_protocol                  = "tcp"
  from_port                    = local.ports.identity
  to_port                      = local.ports.identity
}

resource "aws_vpc_security_group_ingress_rule" "alb_from_service" {
  for_each                     = local.alb_dependency_rules
  description                  = "${each.value.client} HTTPS to the private ${each.value.target} listener"
  security_group_id            = module.load_balancer.security_group_id
  referenced_security_group_id = local.app_security_group_ids[each.value.client]
  ip_protocol                  = "tcp"
  from_port                    = each.value.port
  to_port                      = each.value.port
}

resource "aws_vpc_security_group_egress_rule" "service_to_alb" {
  for_each                     = local.alb_dependency_rules
  description                  = "${each.value.client} HTTPS egress to the private ${each.value.target} listener"
  security_group_id            = local.app_security_group_ids[each.value.client]
  referenced_security_group_id = module.load_balancer.security_group_id
  ip_protocol                  = "tcp"
  from_port                    = each.value.port
  to_port                      = each.value.port
}

resource "aws_vpc_security_group_ingress_rule" "alb_from_notification_auxiliary" {
  count                        = local.notification_auxiliary_host_enabled && local.load_balancer ? 2 : 0
  description                  = "Notification auxiliary host HTTPS to the private ${["identity", "notification"][count.index]} listener"
  security_group_id            = module.load_balancer.security_group_id
  referenced_security_group_id = aws_security_group.notification_auxiliary[0].id
  ip_protocol                  = "tcp"
  from_port                    = [local.ports.identity, 8086][count.index]
  to_port                      = [local.ports.identity, 8086][count.index]
}

resource "aws_vpc_security_group_egress_rule" "notification_auxiliary_to_alb" {
  count                        = local.notification_auxiliary_host_enabled && local.load_balancer ? 2 : 0
  description                  = "Notification auxiliary host HTTPS egress to the private ${["identity", "notification"][count.index]} listener"
  security_group_id            = aws_security_group.notification_auxiliary[0].id
  referenced_security_group_id = module.load_balancer.security_group_id
  ip_protocol                  = "tcp"
  from_port                    = [local.ports.identity, 8086][count.index]
  to_port                      = [local.ports.identity, 8086][count.index]
}

resource "aws_vpc_security_group_ingress_rule" "alb_from_bastion" {
  for_each          = local.load_balancer && (local.qa_pages || local.internal_alb_discovery) && local.settings.bastion_ip != null ? local.alb_bastion_ports : {}
  description       = "HTTPS to the private ${each.key} listener from the Shared Bastion"
  security_group_id = module.load_balancer.security_group_id
  cidr_ipv4         = "${local.settings.bastion_ip}/32"
  ip_protocol       = "tcp"
  from_port         = each.value
  to_port           = each.value
}

resource "aws_vpc_security_group_egress_rule" "discovery_to_app" {
  for_each                     = local.private_nlb_present ? local.enabled_service_ports : {}
  description                  = "TCP passthrough and health checks to ${each.key}"
  security_group_id            = aws_security_group.discovery[0].id
  referenced_security_group_id = local.app_security_group_ids[each.key]
  ip_protocol                  = "tcp"
  from_port                    = each.value
  to_port                      = each.value
}

resource "aws_vpc_security_group_ingress_rule" "app_from_discovery" {
  for_each                     = local.private_nlb_present ? local.enabled_service_ports : {}
  description                  = "TCP from the private NLB to ${each.key}"
  security_group_id            = local.app_security_group_ids[each.key]
  referenced_security_group_id = aws_security_group.discovery[0].id
  ip_protocol                  = "tcp"
  from_port                    = each.value
  to_port                      = each.value
}

resource "aws_lb" "discovery" {
  count              = local.private_nlb_present ? 1 : 0
  name               = "${local.name}-discovery"
  internal           = true
  load_balancer_type = "network"
  subnets            = local.fargate_subnet_ids
  security_groups    = [aws_security_group.discovery[0].id]
}

resource "aws_lb_target_group" "discovery" {
  for_each             = local.private_nlb_present ? local.enabled_service_ports : {}
  name                 = "${local.name}-${each.key}-nlb"
  port                 = each.value
  protocol             = "TCP"
  target_type          = "ip"
  vpc_id               = local.vpc_id
  deregistration_delay = 30
  preserve_client_ip   = false

  health_check {
    protocol = "TCP"
    port     = "traffic-port"
  }
}

resource "aws_lb_listener" "discovery" {
  for_each          = local.private_nlb_present ? local.enabled_service_ports : {}
  load_balancer_arn = aws_lb.discovery[0].arn
  port              = each.value
  protocol          = "TCP"

  default_action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.discovery[each.key].arn
  }
}

resource "aws_route53_zone" "discovery" {
  count = local.private_nlb_discovery || local.internal_alb_discovery ? 1 : 0
  name  = local.namespace

  vpc {
    vpc_id = local.vpc_id
  }

  lifecycle {
    # Route 53 gestiona la asociación cross-account desde el root Shared.
    ignore_changes = [vpc]
  }
}

resource "aws_route53_record" "discovery" {
  for_each = local.private_nlb_attached || local.qa_alb_discovery ? local.services : local.internal_alb_discovery && local.load_balancer ? local.runtime_services : toset([])
  zone_id  = aws_route53_zone.discovery[0].zone_id
  name     = "${each.key}.${local.namespace}"
  type     = "A"

  alias {
    name                   = local.qa_alb_discovery || local.internal_alb_discovery ? module.load_balancer.dns_name : aws_lb.discovery[0].dns_name
    zone_id                = local.qa_alb_discovery || local.internal_alb_discovery ? module.load_balancer.zone_id : aws_lb.discovery[0].zone_id
    evaluate_target_health = false
  }

  depends_on = [module.load_balancer, aws_vpc_security_group_ingress_rule.alb_from_patient, aws_vpc_security_group_egress_rule.patient_to_alb, aws_vpc_security_group_ingress_rule.alb_from_service, aws_vpc_security_group_egress_rule.service_to_alb, aws_vpc_security_group_ingress_rule.alb_from_bastion]
}
