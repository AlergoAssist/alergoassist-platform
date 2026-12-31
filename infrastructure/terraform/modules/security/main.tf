terraform {
  required_version = ">= 1.10, < 2.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = ">= 6.0, < 7.0"
    }
  }
}

resource "aws_security_group" "app" {
  for_each    = var.services
  name        = "${var.name}-${each.key}"
  description = "Private ${each.key} service"
  vpc_id      = var.vpc_id
}

resource "aws_vpc_security_group_egress_rule" "dns_udp" {
  for_each          = var.services
  description       = "VPC DNS resolution over UDP"
  security_group_id = aws_security_group.app[each.key].id
  cidr_ipv4         = "${cidrhost(var.vpc_cidr, 2)}/32"
  ip_protocol       = "udp"
  from_port         = 53
  to_port           = 53
}

resource "aws_vpc_security_group_egress_rule" "dns_tcp" {
  for_each          = var.services
  description       = "VPC DNS resolution over TCP"
  security_group_id = aws_security_group.app[each.key].id
  cidr_ipv4         = "${cidrhost(var.vpc_cidr, 2)}/32"
  ip_protocol       = "tcp"
  from_port         = 53
  to_port           = 53
}

resource "aws_vpc_security_group_egress_rule" "internet_https" {
  for_each          = var.internet_egress ? var.services : toset([])
  description       = "Approved outbound HTTPS through the QA NAT gateway"
  security_group_id = aws_security_group.app[each.key].id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
}

resource "aws_vpc_security_group_egress_rule" "notification_smtp" {
  count             = var.internet_egress && contains(var.services, "notification") && var.notification_mail_enabled ? 1 : 0
  description       = "Notification opt-in SMTP submission through the approved NAT gateway"
  security_group_id = aws_security_group.app["notification"].id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 587
  to_port           = 587
}

resource "aws_vpc_security_group_ingress_rule" "identity_from_patient" {
  description                  = "Patient HTTPS requests to Identity"
  security_group_id            = aws_security_group.app["identity"].id
  referenced_security_group_id = aws_security_group.app["patient"].id
  ip_protocol                  = "tcp"
  from_port                    = 8081
  to_port                      = 8081
}

resource "aws_vpc_security_group_egress_rule" "patient_to_identity" {
  description                  = "HTTPS to the Identity verification API"
  security_group_id            = aws_security_group.app["patient"].id
  referenced_security_group_id = aws_security_group.app["identity"].id
  ip_protocol                  = "tcp"
  from_port                    = 8081
  to_port                      = 8081
}

resource "aws_vpc_security_group_ingress_rule" "notification_from_dependency" {
  for_each = contains(var.services, "notification") ? {
    identity = 8081
    patient  = 8082
  } : {}

  description                  = "Notification HTTPS requests to ${each.key}"
  security_group_id            = aws_security_group.app[each.key].id
  referenced_security_group_id = aws_security_group.app["notification"].id
  ip_protocol                  = "tcp"
  from_port                    = each.value
  to_port                      = each.value
}

resource "aws_vpc_security_group_egress_rule" "notification_to_dependency" {
  for_each = contains(var.services, "notification") ? {
    identity = 8081
    patient  = 8082
  } : {}

  description                  = "Notification HTTPS egress to ${each.key}"
  security_group_id            = aws_security_group.app["notification"].id
  referenced_security_group_id = aws_security_group.app[each.key].id
  ip_protocol                  = "tcp"
  from_port                    = each.value
  to_port                      = each.value
}

resource "aws_vpc_security_group_ingress_rule" "appointment_to_dependency" {
  for_each = contains(var.services, "appointment") ? {
    identity = 8081
    patient  = 8082
  } : {}

  description                  = "Appointment HTTPS requests to ${each.key}"
  security_group_id            = aws_security_group.app[each.key].id
  referenced_security_group_id = aws_security_group.app["appointment"].id
  ip_protocol                  = "tcp"
  from_port                    = each.value
  to_port                      = each.value
}

resource "aws_vpc_security_group_egress_rule" "appointment_to_dependency" {
  for_each = contains(var.services, "appointment") ? {
    identity = 8081
    patient  = 8082
  } : {}

  description                  = "Appointment HTTPS egress to ${each.key}"
  security_group_id            = aws_security_group.app["appointment"].id
  referenced_security_group_id = aws_security_group.app[each.key].id
  ip_protocol                  = "tcp"
  from_port                    = each.value
  to_port                      = each.value
}

resource "aws_vpc_security_group_ingress_rule" "appointment_from_consultation" {
  count                        = contains(var.services, "consultation") && contains(var.services, "appointment") ? 1 : 0
  description                  = "Consultation HTTPS requests to Appointment"
  security_group_id            = aws_security_group.app["appointment"].id
  referenced_security_group_id = aws_security_group.app["consultation"].id
  ip_protocol                  = "tcp"
  from_port                    = 8083
  to_port                      = 8083
}

resource "aws_vpc_security_group_egress_rule" "consultation_to_appointment" {
  count                        = contains(var.services, "consultation") && contains(var.services, "appointment") ? 1 : 0
  description                  = "Consultation HTTPS egress to Appointment"
  security_group_id            = aws_security_group.app["consultation"].id
  referenced_security_group_id = aws_security_group.app["appointment"].id
  ip_protocol                  = "tcp"
  from_port                    = 8083
  to_port                      = 8083
}

resource "aws_vpc_security_group_ingress_rule" "bastion_to_app" {
  for_each          = var.bastion_ip != null ? var.services : toset([])
  description       = "HTTPS from the approved Shared Bastion"
  security_group_id = aws_security_group.app[each.key].id
  cidr_ipv4         = "${var.bastion_ip}/32"
  ip_protocol       = "tcp"
  from_port         = var.ports[each.key]
  to_port           = var.ports[each.key]
}

resource "aws_vpc_security_group_egress_rule" "identity_to_ad" {
  count             = var.ad == null ? 0 : 1
  description       = "LDAPS to the approved Shared domain controller"
  security_group_id = aws_security_group.app["identity"].id
  cidr_ipv4         = "${var.ad.ip}/32"
  ip_protocol       = "tcp"
  from_port         = 636
  to_port           = 636
}

output "app_security_group_ids" {
  value = { for service, group in aws_security_group.app : service => group.id }
}

output "consultation_appointment_rules" {
  value = {
    ingress_count = length(aws_vpc_security_group_ingress_rule.appointment_from_consultation)
    egress_port   = try(aws_vpc_security_group_egress_rule.consultation_to_appointment[0].to_port, null)
  }
}

output "identity_patient_rule" {
  value = {
    patient_security_group_id = aws_vpc_security_group_ingress_rule.identity_from_patient.referenced_security_group_id
  }
}

output "egress_rule_counts" {
  value = {
    dns_udp = length(aws_vpc_security_group_egress_rule.dns_udp)
    dns_tcp = length(aws_vpc_security_group_egress_rule.dns_tcp)
  }
}
