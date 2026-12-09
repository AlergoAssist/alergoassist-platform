locals {
  task_baseline = var.name == "prod" ? 2 : 1
  scaling_min   = coalesce(local.settings.fargate_scaling.min_capacity, local.task_baseline)
  scaling_max   = coalesce(local.settings.fargate_scaling.max_capacity, local.scaling_min + 1)
  scaling_metrics = {
    ECSServiceAverageCPUUtilization    = local.settings.fargate_scaling.cpu_target
    ECSServiceAverageMemoryUtilization = local.settings.fargate_scaling.memory_target
  }

  scaling_policies = {
    for pair in setproduct(local.services, keys(local.scaling_metrics)) :
    "${pair[0]}/${pair[1]}" => { service = pair[0], metric = pair[1] }
    if local.fargate && (local.settings.start_fargate || local.qa_pages)
  }
}

resource "aws_appautoscaling_target" "app" {
  for_each           = aws_ecs_service.app
  service_namespace  = "ecs"
  scalable_dimension = "ecs:service:DesiredCount"
  resource_id        = "service/${aws_ecs_cluster.app[0].name}/${each.value.name}"

  # Updating an existing target clamps the current desired count to these bounds.
  min_capacity = local.settings.start_fargate ? local.scaling_min : 0
  max_capacity = local.settings.start_fargate ? local.scaling_max : 0

  suspended_state {
    dynamic_scaling_in_suspended  = !local.settings.start_fargate
    dynamic_scaling_out_suspended = !local.settings.start_fargate
    scheduled_scaling_suspended   = true
  }
}

resource "aws_appautoscaling_policy" "app" {
  for_each           = local.scaling_policies
  name               = "${local.name}-${each.value.service}-${each.value.metric}"
  policy_type        = "TargetTrackingScaling"
  resource_id        = aws_appautoscaling_target.app[each.value.service].resource_id
  scalable_dimension = aws_appautoscaling_target.app[each.value.service].scalable_dimension
  service_namespace  = aws_appautoscaling_target.app[each.value.service].service_namespace

  target_tracking_scaling_policy_configuration {
    target_value       = local.scaling_metrics[each.value.metric]
    scale_in_cooldown  = 300
    scale_out_cooldown = 60

    predefined_metric_specification {
      predefined_metric_type = each.value.metric
    }
  }
}
