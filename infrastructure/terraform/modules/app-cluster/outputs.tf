output "cluster_name" {
  value = try(aws_ecs_cluster.this[0].name, null)
}

output "capacity_provider_name" {
  value = try(aws_ecs_capacity_provider.this[0].name, null)
}

output "autoscaling_group_name" {
  value = try(aws_autoscaling_group.this[0].name, null)
}

output "instance_security_group_id" {
  value = try(aws_security_group.instance[0].id, null)
}

output "task_definition_arns" {
  value = { for service, definition in aws_ecs_task_definition.app : service => definition.arn }
}

output "service_names" {
  value = { for service, ecs_service in aws_ecs_service.app : service => ecs_service.name }
}

output "service_desired_counts" {
  value = { for service, ecs_service in aws_ecs_service.app : service => ecs_service.desired_count }
}
