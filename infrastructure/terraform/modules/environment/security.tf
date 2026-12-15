resource "aws_security_group" "app" {
  for_each    = local.services
  name        = "${local.name}-${each.key}"
  description = "Private ${each.key} service"
  vpc_id      = aws_vpc.this.id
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

resource "aws_vpc_security_group_ingress_rule" "appointment_to_dependency" {
  for_each = contains(local.services, "appointment") ? {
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
  for_each = contains(local.services, "appointment") ? {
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
  count                        = contains(local.services, "consultation") && contains(local.services, "appointment") ? 1 : 0
  description                  = "Consultation HTTPS requests to Appointment"
  security_group_id            = aws_security_group.app["appointment"].id
  referenced_security_group_id = aws_security_group.app["consultation"].id
  ip_protocol                  = "tcp"
  from_port                    = 8083
  to_port                      = 8083
}

resource "aws_vpc_security_group_egress_rule" "consultation_to_appointment" {
  count                        = contains(local.services, "consultation") && contains(local.services, "appointment") ? 1 : 0
  description                  = "Consultation HTTPS egress to Appointment"
  security_group_id            = aws_security_group.app["consultation"].id
  referenced_security_group_id = aws_security_group.app["appointment"].id
  ip_protocol                  = "tcp"
  from_port                    = 8083
  to_port                      = 8083
}

resource "aws_route" "app_bastion" {
  count                     = local.settings.route_peering && local.settings.bastion_ip != null && local.settings.bastion_ip != try(local.settings.ad.ip, null) ? 1 : 0
  route_table_id            = aws_route_table.app.id
  destination_cidr_block    = "${local.settings.bastion_ip}/32"
  vpc_peering_connection_id = data.aws_vpc_peering_connection.active[0].id
}

resource "aws_vpc_security_group_ingress_rule" "bastion_to_app" {
  for_each          = local.settings.bastion_ip != null ? local.services : toset([])
  description       = "HTTPS from the approved Shared Bastion"
  security_group_id = aws_security_group.app[each.key].id
  cidr_ipv4         = "${local.settings.bastion_ip}/32"
  ip_protocol       = "tcp"
  from_port         = local.ports[each.key]
  to_port           = local.ports[each.key]
}

resource "aws_vpc_security_group_egress_rule" "identity_to_ad" {
  count             = local.settings.ad == null ? 0 : 1
  description       = "LDAPS to the approved Shared domain controller"
  security_group_id = aws_security_group.app["identity"].id
  cidr_ipv4         = "${local.settings.ad.ip}/32"
  ip_protocol       = "tcp"
  from_port         = 636
  to_port           = 636
}

resource "aws_route53_zone" "ad" {
  count = local.settings.ad == null ? 0 : 1
  name  = local.settings.ad.hostname

  vpc {
    vpc_id = aws_vpc.this.id
  }
}

resource "aws_route53_record" "ad" {
  count   = local.settings.ad == null ? 0 : 1
  zone_id = aws_route53_zone.ad[0].zone_id
  name    = local.settings.ad.hostname
  type    = "A"
  ttl     = 60
  records = [local.settings.ad.ip]
}

module "database" {
  source          = "../database"
  count           = local.settings.databases ? 1 : 0
  name            = local.name
  is_prod         = var.name == "prod"
  vpc_id          = aws_vpc.this.id
  subnet_ids      = [for subnet in aws_subnet.data : subnet.id]
  app_groups      = { for service, sg in aws_security_group.app : service => sg.id }
  bastion_ip      = local.settings.bastion_ip
  physical        = local.isolation == "physical"
  instance_class  = local.settings.database_class
  multi_az        = local.settings.database_multi_az
  log_kms_key_arn = local.settings.log_kms_key_arn
}

resource "aws_secretsmanager_secret" "application" {
  for_each                = local.settings.databases ? local.services : toset([])
  name                    = "alergoassist/${var.name}/${each.key}/runtime"
  description             = "Runtime settings populated outside Terraform for ${each.key}"
  kms_key_id              = local.settings.secret_kms_key_arn
  recovery_window_in_days = 30
}

resource "aws_cloudwatch_log_group" "flow" {
  count             = local.settings.flow_log_role_arn == null ? 0 : 1
  name              = "/alergoassist/${var.name}/vpc-flow"
  retention_in_days = var.name == "prod" ? 30 : 7
  kms_key_id        = local.settings.log_kms_key_arn
}

resource "aws_flow_log" "rejected" {
  count                    = local.settings.flow_log_role_arn == null ? 0 : 1
  vpc_id                   = aws_vpc.this.id
  traffic_type             = "REJECT"
  max_aggregation_interval = 600
  log_destination_type     = "cloud-watch-logs"
  log_destination          = aws_cloudwatch_log_group.flow[0].arn
  iam_role_arn             = local.settings.flow_log_role_arn
}
