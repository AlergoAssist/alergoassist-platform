terraform {
  required_version = ">= 1.10, < 2.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = ">= 6.0, < 7.0"
    }
  }
}

locals {
  active = var.enabled && var.active
  task_cpu = {
    for service in keys(var.workloads) : service => try(var.task_cpu[service], 512)
  }
  task_memory = {
    for service in keys(var.workloads) : service => try(var.task_memory[service], 1024)
  }
  task_counts = {
    for service in keys(var.workloads) : service => local.active ? var.task_count : 0
  }
  image_repositories = toset(var.ecr_repository_arns)
}

data "aws_iam_instance_profile" "existing" {
  count = var.enabled && var.instance_profile_name != null ? 1 : 0
  name  = var.instance_profile_name
}

resource "terraform_data" "guardrails" {
  input = {
    enabled = var.enabled
    active  = var.active
  }

  lifecycle {
    precondition {
      condition = !var.enabled || (
        can(regex("^ami-[a-f0-9]{17}$", var.ami_id)) &&
        var.min_size >= 0 &&
        var.desired_size >= var.min_size &&
        var.max_size >= var.desired_size &&
        var.desired_size <= 10
      )
      error_message = "An enabled app-cluster requires an approved AMI and coherent ASG capacity between zero and ten instances."
    }
    precondition {
      condition     = alltrue([for cpu in values(local.task_cpu) : cpu > 0 && floor(cpu) == cpu]) && alltrue([for memory in values(local.task_memory) : memory > 0 && floor(memory) == memory])
      error_message = "Each EC2 task CPU and memory reservation must be a positive whole number."
    }
    precondition {
      condition = !var.enabled || (
        toset(keys(var.task_execution_role_arns)) == toset(keys(var.workloads)) &&
        alltrue([for arn in values(var.task_execution_role_arns) : can(regex("^arn:aws:iam::[0-9]{12}:role/[A-Za-z0-9_+=,.@/-]+$", arn))])
      )
      error_message = "Each enabled EC2 service requires an explicitly approved same-account task execution role ARN."
    }
    precondition {
      condition     = !var.enabled || var.instance_profile_name == null || length(trimspace(var.instance_profile_name)) > 0
      error_message = "A reused EC2 instance profile name must not be empty."
    }
  }
}

resource "aws_ecs_cluster" "this" {
  count      = var.enabled ? 1 : 0
  name       = var.name
  depends_on = [terraform_data.guardrails]
}

resource "aws_security_group" "instance" {
  count       = var.enabled ? 1 : 0
  name        = "${var.name}-ecs-instance"
  description = "Private ECS container instance egress"
  vpc_id      = var.vpc_id
}

resource "aws_vpc_security_group_egress_rule" "instance_https" {
  count             = var.enabled ? 1 : 0
  security_group_id = aws_security_group.instance[0].id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
  description       = "AWS APIs and private service endpoints"
}

resource "aws_vpc_security_group_egress_rule" "instance_dns" {
  count             = var.enabled ? 1 : 0
  security_group_id = aws_security_group.instance[0].id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "udp"
  from_port         = 53
  to_port           = 53
  description       = "VPC DNS resolution"
}

resource "aws_vpc_security_group_egress_rule" "instance_dns_tcp" {
  count             = var.enabled ? 1 : 0
  security_group_id = aws_security_group.instance[0].id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 53
  to_port           = 53
  description       = "VPC DNS TCP fallback"
}

resource "aws_iam_role" "instance" {
  count = var.enabled && var.instance_profile_name == null ? 1 : 0
  name  = "${var.name}-ecs-instance"

  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "ec2.amazonaws.com" }
      Action    = "sts:AssumeRole"
    }]
  })

  tags = { Name = "${var.name}-ecs-instance" }
}

resource "aws_iam_role_policy" "instance" {
  count = var.enabled && var.instance_profile_name == null ? 1 : 0
  name  = "${var.name}-ecs-instance-minimal"
  role  = aws_iam_role.instance[0].id

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect   = "Allow"
        Action   = ["ecs:RegisterContainerInstance", "ecs:DeregisterContainerInstance", "ecs:Poll", "ecs:StartTelemetrySession", "ecs:DiscoverPollEndpoint", "ecs:UpdateContainerInstancesState", "ecs:Submit*", "ecs:Describe*", "ecs:List*", "ecs:TagResource"]
        Resource = "*"
      },
      {
        Effect   = "Allow"
        Action   = ["ecr:GetAuthorizationToken"]
        Resource = "*"
      },
      {
        Effect   = "Allow"
        Action   = ["ecr:BatchCheckLayerAvailability", "ecr:BatchGetImage", "ecr:GetDownloadUrlForLayer"]
        Resource = length(local.image_repositories) == 0 ? ["*"] : local.image_repositories
      },
      {
        Effect   = "Allow"
        Action   = ["ssm:UpdateInstanceInformation", "ssmmessages:CreateControlChannel", "ssmmessages:CreateDataChannel", "ssmmessages:OpenControlChannel", "ssmmessages:OpenDataChannel"]
        Resource = "*"
      }
    ]
  })
}

resource "aws_iam_instance_profile" "this" {
  count = var.enabled && var.instance_profile_name == null ? 1 : 0
  name  = "${var.name}-ecs-instance"
  role  = aws_iam_role.instance[0].name
}

resource "aws_launch_template" "this" {
  count         = var.enabled ? 1 : 0
  name_prefix   = "${var.name}-ecs-"
  image_id      = var.ami_id
  instance_type = var.instance_type

  iam_instance_profile {
    name = var.instance_profile_name != null ? data.aws_iam_instance_profile.existing[0].name : aws_iam_instance_profile.this[0].name
  }

  vpc_security_group_ids = [aws_security_group.instance[0].id]

  user_data = base64encode(replace(join("\n", [
    "#!/bin/bash",
    "set -euo pipefail",
    "cat >/etc/ecs/ecs.config <<'EOF'",
    "ECS_CLUSTER=${var.name}",
    "ECS_ENABLE_TASK_IAM_ROLE=true",
    "ECS_ENABLE_TASK_IAM_ROLE_NETWORK_HOST=true",
    "ECS_AWSVPC_BLOCK_IMDS=true",
    "ECS_AVAILABLE_LOGGING_DRIVERS=[\"json-file\",\"awslogs\"]",
    "ECS_ENGINE_TASK_CLEANUP_WAIT_DURATION=10m",
    "EOF",
    "",
  ]), "\r\n", "\n"))

  metadata_options {
    http_endpoint               = "enabled"
    http_tokens                 = "required"
    http_put_response_hop_limit = 1
  }

  block_device_mappings {
    device_name = "/dev/xvda"
    ebs {
      encrypted             = var.root_volume_encrypted ? true : null
      volume_type           = "gp3"
      volume_size           = 30
      delete_on_termination = true
    }
  }

  tag_specifications {
    resource_type = "instance"
    tags          = { Name = "${var.name}-ecs" }
  }
}

resource "aws_autoscaling_group" "this" {
  count                 = var.enabled ? 1 : 0
  name                  = "${var.name}-ecs"
  min_size              = var.active ? var.min_size : 0
  desired_capacity      = var.active ? var.desired_size : 0
  max_size              = var.active ? var.max_size : 0
  vpc_zone_identifier   = var.subnet_ids
  health_check_type     = "EC2"
  protect_from_scale_in = false

  launch_template {
    id      = aws_launch_template.this[0].id
    version = aws_launch_template.this[0].latest_version
  }

  tag {
    key                 = "Name"
    value               = "${var.name}-ecs"
    propagate_at_launch = true
  }
}

resource "aws_ecs_capacity_provider" "this" {
  count = var.enabled ? 1 : 0
  name  = "${var.name}-ec2"

  auto_scaling_group_provider {
    auto_scaling_group_arn         = aws_autoscaling_group.this[0].arn
    managed_termination_protection = "DISABLED"

    managed_scaling {
      status                    = "ENABLED"
      target_capacity           = 100
      minimum_scaling_step_size = 1
      maximum_scaling_step_size = 1
    }
  }
}

resource "aws_ecs_cluster_capacity_providers" "this" {
  count              = var.enabled ? 1 : 0
  cluster_name       = aws_ecs_cluster.this[0].name
  capacity_providers = [aws_ecs_capacity_provider.this[0].name]

  default_capacity_provider_strategy {
    capacity_provider = aws_ecs_capacity_provider.this[0].name
    weight            = 1
    base              = 0
  }
}

resource "aws_ecs_task_definition" "app" {
  for_each                 = var.enabled ? var.workloads : {}
  family                   = "${var.name}-${each.key}"
  requires_compatibilities = ["EC2"]
  network_mode             = "awsvpc"
  cpu                      = local.task_cpu[each.key]
  memory                   = local.task_memory[each.key]
  execution_role_arn       = var.task_execution_role_arns[each.key]
  task_role_arn            = try(var.task_role_arns[each.key], null)
  enable_fault_injection   = var.environment_name == "qa" ? false : null

  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "X86_64"
  }

  volume {
    name                = "scratch"
    configure_at_launch = false
  }

  volume {
    name                = "envoy-config"
    configure_at_launch = false
  }

  container_definitions = jsonencode(concat([
    {
      name                   = "prepare-scratch"
      image                  = each.value.image
      user                   = "0:0"
      essential              = false
      readonlyRootFilesystem = true
      entryPoint             = ["/bin/sh", "-ec"]
      command                = ["chmod 1777 /tmp"]
      mountPoints            = [{ sourceVolume = "scratch", containerPath = "/tmp", readOnly = false }]
      linuxParameters        = { capabilities = { add = [], drop = ["ALL"] } }
      environment            = []
      portMappings           = []
      systemControls         = []
      volumesFrom            = []
    },
    ], each.value.envoy_enabled ? [{
      name                   = "prepare-envoy"
      image                  = each.value.image
      user                   = "0:0"
      essential              = false
      readonlyRootFilesystem = true
      entryPoint             = ["/bin/sh", "-ec"]
      command                = ["printf '%s' \"$${ENVOY_CONFIG_YAML:?}\" > /config/envoy.yaml; printf '%s' \"$${ENVOY_UPSTREAM_CA_PEM:?}\" > /config/consultation-ca.pem; chmod 0644 /config/envoy.yaml /config/consultation-ca.pem"]
      mountPoints            = [{ sourceVolume = "envoy-config", containerPath = "/config", readOnly = false }]
      dependsOn              = [{ containerName = "prepare-scratch", condition = "SUCCESS" }]
      linuxParameters        = { capabilities = { add = [], drop = ["ALL"] } }
      environment            = [{ name = "ENVOY_CONFIG_YAML", value = each.value.envoy_config }]
      secrets                = [for name, field in each.value.envoy_secret_fields : { name = name, valueFrom = "${each.value.secret_arn}:${field}::" }]
      portMappings           = []
      systemControls         = []
      volumesFrom            = []
      }] : [], each.value.envoy_enabled ? [{
      name                   = "envoy"
      image                  = each.value.envoy_image
      user                   = "101:101"
      essential              = true
      readonlyRootFilesystem = true
      command                = ["envoy", "-c", "/etc/envoy/envoy.yaml", "--service-node", "consultation-envoy"]
      mountPoints            = [{ sourceVolume = "envoy-config", containerPath = "/etc/envoy", readOnly = true }]
      dependsOn              = [{ containerName = "prepare-envoy", condition = "SUCCESS" }, { containerName = each.key, condition = "START" }]
      linuxParameters        = { capabilities = { add = [], drop = ["ALL"] } }
      environment            = []
      portMappings           = [{ containerPort = each.value.edge_port, hostPort = each.value.edge_port, protocol = "tcp" }]
      systemControls         = []
      volumesFrom            = []
      logConfiguration = {
        logDriver = "awslogs"
        options = {
          awslogs-group         = try(var.log_group_arns[each.key], "")
          awslogs-region        = var.region
          awslogs-stream-prefix = "envoy"
          mode                  = "non-blocking"
        }
      }
      }] : [], [{
      name                   = each.key
      image                  = each.value.image
      user                   = "10001:10001"
      essential              = true
      readonlyRootFilesystem = true
      mountPoints            = [{ sourceVolume = "scratch", containerPath = "/tmp", readOnly = false }]
      dependsOn              = [{ containerName = "prepare-scratch", condition = "SUCCESS" }]
      linuxParameters        = { capabilities = { add = [], drop = ["ALL"] } }
      entryPoint             = each.value.entrypoint
      command                = each.value.command
      portMappings = concat(
        [{ containerPort = each.value.port, hostPort = each.value.port, protocol = "tcp" }],
        [for port in each.value.additional_ports : { containerPort = port, hostPort = port, protocol = "tcp" }],
      )
      systemControls = []
      volumesFrom    = []
      environment    = [for name, value in each.value.env : { name = name, value = value }]
      secrets = concat(
        [for name, field in each.value.secret_fields : { name = name, valueFrom = "${each.value.secret_arn}:${field}::" }],
        [for name, value_from in try(each.value.secret_refs, {}) : { name = name, valueFrom = value_from }],
      )
      healthCheck = {
        command     = ["CMD-SHELL", each.value.healthcheck]
        interval    = 10
        timeout     = 5
        retries     = 5
        startPeriod = 90
      }
      logConfiguration = {
        logDriver = "awslogs"
        options = {
          awslogs-group         = try(var.log_group_arns[each.key], "")
          awslogs-region        = var.region
          awslogs-stream-prefix = "ecs"
          mode                  = "non-blocking"
        }
      }
    }]
  ))

  lifecycle {
    # CD administra las revisiones de aplicación después de crear la línea base.
    ignore_changes = [container_definitions]
  }
}

resource "aws_ecs_service" "app" {
  for_each                           = var.enabled ? var.workloads : {}
  name                               = each.key
  cluster                            = aws_ecs_cluster.this[0].id
  task_definition                    = aws_ecs_task_definition.app[each.key].arn
  desired_count                      = local.task_counts[each.key]
  enable_execute_command             = false
  availability_zone_rebalancing      = "ENABLED"
  deployment_minimum_healthy_percent = 100
  deployment_maximum_percent         = 200
  health_check_grace_period_seconds  = contains(keys(var.target_group_arns), each.key) ? 120 : null

  launch_type = each.key == "notification" && length(try(var.placement_constraints[each.key], [])) > 0 ? "EC2" : null

  dynamic "capacity_provider_strategy" {
    for_each = each.key == "notification" && length(try(var.placement_constraints[each.key], [])) > 0 ? [] : [true]
    content {
      capacity_provider = aws_ecs_capacity_provider.this[0].name
      weight            = 1
      base              = 0
    }
  }

  network_configuration {
    subnets          = var.subnet_ids
    security_groups  = [var.security_group_ids[each.key]]
    assign_public_ip = false
  }

  dynamic "placement_constraints" {
    for_each = try(var.placement_constraints[each.key], [])
    content {
      type       = "memberOf"
      expression = placement_constraints.value
    }
  }

  dynamic "load_balancer" {
    for_each = contains(keys(var.target_group_arns), each.key) ? [var.target_group_arns[each.key]] : []
    content {
      target_group_arn = load_balancer.value
      container_name   = each.value.edge_container_name
      container_port   = each.value.edge_port
    }
  }

  dynamic "service_registries" {
    for_each = contains(keys(var.discovery_service_arns), each.key) ? [var.discovery_service_arns[each.key]] : []
    content {
      registry_arn = service_registries.value
    }
  }

  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  lifecycle {
    # CD administra las revisiones de aplicación después de crear la línea base.
    ignore_changes = [task_definition]
  }
}
