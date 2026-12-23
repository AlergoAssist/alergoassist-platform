module "parameters" {
  source = "../parameters"

  environment = var.name
  parameters = {
    "network/vpc_id" = {
      value   = module.network.vpc_id
      enabled = true
    }
    "network/application_subnet_ids" = {
      value   = jsonencode(module.network.app_subnet_ids)
      enabled = true
    }
    "network/data_subnet_ids" = {
      value   = jsonencode(module.network.data_subnet_ids)
      enabled = true
    }
    "runtime/qa_mode" = {
      value   = local.settings.qa_mode
      enabled = var.name == "qa"
    }
    "security/application_sg_ids" = {
      value   = jsonencode(module.security.app_security_group_ids)
      enabled = true
    }
    "ecs/cluster_name" = {
      value   = try(aws_ecs_cluster.app[0].name, module.app_cluster.cluster_name)
      enabled = local.runtime_active
    }
    "ecs/capacity_provider_name" = {
      value   = module.app_cluster.capacity_provider_name
      enabled = local.ec2 && local.runtime_active
    }
    "ecs/autoscaling_group_name" = {
      value   = module.app_cluster.autoscaling_group_name
      enabled = local.ec2 && local.runtime_active
    }
    "alb/arn" = {
      value   = module.load_balancer.arn
      enabled = local.load_balancer
    }
    "alb/dns_name" = {
      value   = module.load_balancer.dns_name
      enabled = local.load_balancer
    }
    "alb/target_group_arns" = {
      value   = jsonencode(module.load_balancer.target_group_arns)
      enabled = local.load_balancer
    }
    "api-gateway/api_id" = {
      value   = module.api_gateway.api_id
      enabled = local.gateway_endpoint
    }
    "api-gateway/endpoint" = {
      value   = module.api_gateway.endpoint
      enabled = local.gateway_endpoint
    }
    "api-gateway/vpc_link_id" = {
      value   = module.api_gateway.vpc_link_id
      enabled = local.gateway
    }
    "database/instance_ids" = {
      value   = jsonencode(try(module.database[0].instance_ids, {}))
      enabled = local.settings.databases
    }
  }
}

output "parameter_names" {
  description = "Non-sensitive SSM parameter names available to deployment tooling."
  value       = module.parameters.parameter_names
}
