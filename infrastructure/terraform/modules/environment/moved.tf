# Preserve the pre-extraction state addresses when the network and application
# security resources are managed by their dedicated child modules.
moved {
  from = aws_vpc.this
  to   = module.network.aws_vpc.this
}

moved {
  from = aws_subnet.app
  to   = module.network.aws_subnet.app
}

moved {
  from = aws_subnet.data
  to   = module.network.aws_subnet.data
}

moved {
  from = aws_route_table.app
  to   = module.network.aws_route_table.app
}

moved {
  from = aws_route_table.data
  to   = module.network.aws_route_table.data
}

moved {
  from = aws_route_table_association.app
  to   = module.network.aws_route_table_association.app
}

moved {
  from = aws_route_table_association.data
  to   = module.network.aws_route_table_association.data
}

moved {
  from = aws_default_security_group.closed
  to   = module.network.aws_default_security_group.closed
}

moved {
  from = aws_vpc_peering_connection.shared
  to   = module.network.aws_vpc_peering_connection.shared
}

moved {
  from = data.aws_vpc_peering_connection.active
  to   = module.network.data.aws_vpc_peering_connection.active
}

moved {
  from = aws_route.ad
  to   = module.network.aws_route.ad
}

moved {
  from = aws_route.bastion
  to   = module.network.aws_route.bastion
}

moved {
  from = aws_route.app_bastion
  to   = module.network.aws_route.app_bastion
}

moved {
  from = aws_route53_zone.ad
  to   = module.network.aws_route53_zone.ad
}

moved {
  from = aws_route53_record.ad
  to   = module.network.aws_route53_record.ad
}

moved {
  from = aws_security_group.app
  to   = module.security.aws_security_group.app
}

moved {
  from = aws_vpc_security_group_ingress_rule.identity_from_patient
  to   = module.security.aws_vpc_security_group_ingress_rule.identity_from_patient
}

moved {
  from = aws_vpc_security_group_egress_rule.patient_to_identity
  to   = module.security.aws_vpc_security_group_egress_rule.patient_to_identity
}

moved {
  from = aws_vpc_security_group_ingress_rule.appointment_to_dependency
  to   = module.security.aws_vpc_security_group_ingress_rule.appointment_to_dependency
}

moved {
  from = aws_vpc_security_group_egress_rule.appointment_to_dependency
  to   = module.security.aws_vpc_security_group_egress_rule.appointment_to_dependency
}

moved {
  from = aws_vpc_security_group_ingress_rule.appointment_from_consultation
  to   = module.security.aws_vpc_security_group_ingress_rule.appointment_from_consultation
}

moved {
  from = aws_vpc_security_group_egress_rule.consultation_to_appointment
  to   = module.security.aws_vpc_security_group_egress_rule.consultation_to_appointment
}

moved {
  from = aws_vpc_security_group_ingress_rule.bastion_to_app
  to   = module.security.aws_vpc_security_group_ingress_rule.bastion_to_app
}

moved {
  from = aws_vpc_security_group_egress_rule.identity_to_ad
  to   = module.security.aws_vpc_security_group_egress_rule.identity_to_ad
}
