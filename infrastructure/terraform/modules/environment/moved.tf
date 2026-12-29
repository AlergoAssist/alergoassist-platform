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

moved {
  from = aws_security_group.alb
  to   = module.load_balancer.aws_security_group.alb
}
moved {
  from = aws_vpc_security_group_egress_rule.alb_to_app
  to   = module.load_balancer.aws_vpc_security_group_egress_rule.alb_to_app
}
moved {
  from = aws_vpc_security_group_ingress_rule.app_from_alb
  to   = module.load_balancer.aws_vpc_security_group_ingress_rule.app_from_alb
}
moved {
  from = aws_lb.app
  to   = module.load_balancer.aws_lb.app
}
moved {
  from = aws_lb_target_group.app
  to   = module.load_balancer.aws_lb_target_group.app
}
moved {
  from = aws_lb_listener.https
  to   = module.load_balancer.aws_lb_listener.https
}
moved {
  from = aws_lb_listener.qa_pages
  to   = module.load_balancer.aws_lb_listener.qa_pages
}
moved {
  from = aws_lb_listener.qa_discovery
  to   = module.load_balancer.aws_lb_listener.qa_discovery
}
moved {
  from = aws_lb_listener_rule.api
  to   = module.load_balancer.aws_lb_listener_rule.api
}
moved {
  from = aws_security_group.vpc_link
  to   = module.api_gateway.aws_security_group.vpc_link
}
moved {
  from = aws_vpc_security_group_egress_rule.vpc_link_to_alb
  to   = module.api_gateway.aws_vpc_security_group_egress_rule.vpc_link_to_alb
}
moved {
  from = aws_vpc_security_group_ingress_rule.alb_from_vpc_link
  to   = module.api_gateway.aws_vpc_security_group_ingress_rule.alb_from_vpc_link
}
moved {
  from = aws_vpc_security_group_egress_rule.vpc_link_to_nlb
  to   = module.api_gateway.aws_vpc_security_group_egress_rule.vpc_link_to_nlb
}
moved {
  from = aws_vpc_security_group_ingress_rule.nlb_from_vpc_link
  to   = module.api_gateway.aws_vpc_security_group_ingress_rule.nlb_from_vpc_link
}
moved {
  from = aws_apigatewayv2_vpc_link.app
  to   = module.api_gateway.aws_apigatewayv2_vpc_link.app
}
moved {
  from = aws_apigatewayv2_api.app
  to   = module.api_gateway.aws_apigatewayv2_api.app
}
moved {
  from = aws_apigatewayv2_integration.alb
  to   = module.api_gateway.aws_apigatewayv2_integration.alb
}
moved {
  from = aws_apigatewayv2_integration.nlb
  to   = module.api_gateway.aws_apigatewayv2_integration.nlb
}
moved {
  from = aws_apigatewayv2_route.app
  to   = module.api_gateway.aws_apigatewayv2_route.app
}
moved {
  from = aws_cloudwatch_log_group.http_api
  to   = module.api_gateway.aws_cloudwatch_log_group.http_api
}
moved {
  from = aws_apigatewayv2_stage.app
  to   = module.api_gateway.aws_apigatewayv2_stage.app
}
moved {
  from = aws_apigatewayv2_domain_name.app
  to   = module.api_gateway.aws_apigatewayv2_domain_name.app
}
moved {
  from = aws_apigatewayv2_api_mapping.app
  to   = module.api_gateway.aws_apigatewayv2_api_mapping.app
}
