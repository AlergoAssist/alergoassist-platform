locals {
  endpoint_services = local.endpoints ? toset(concat(
    ["ecr.api", "ecr.dkr", "logs", "secretsmanager"],
    local.ec2 ? ["ssm", "ssmmessages"] : []
  )) : toset([])
  endpoint_account = { StringEquals = { "aws:PrincipalAccount" = var.account_id } }
  ecr_pull = [
    {
      Effect    = "Allow"
      Principal = "*"
      Action    = "ecr:GetAuthorizationToken"
      Resource  = "*"
      Condition = local.endpoint_account
    },
    {
      Effect    = "Allow"
      Principal = "*"
      Action    = ["ecr:BatchCheckLayerAvailability", "ecr:BatchGetImage", "ecr:GetDownloadUrlForLayer"]
      Resource  = [for image in values(local.images) : "arn:aws:ecr:${local.region}:${local.runtime_account}:repository/${image.repository}"]
      Condition = local.endpoint_account
    }
  ]
  endpoint_policies = {
    "ecr.api" = jsonencode({ Version = "2012-10-17", Statement = local.ecr_pull })
    "ecr.dkr" = jsonencode({ Version = "2012-10-17", Statement = local.ecr_pull })
    logs = jsonencode({
      Version = "2012-10-17"
      Statement = [{
        Effect    = "Allow"
        Principal = "*"
        Action    = ["logs:CreateLogStream", "logs:PutLogEvents"]
        Resource  = "arn:aws:logs:${local.region}:${var.account_id}:log-group:/alergoassist/${var.name}/*:log-stream:*"
        Condition = local.endpoint_account
      }]
    })
    secretsmanager = jsonencode({
      Version = "2012-10-17"
      Statement = [{
        Effect    = "Allow"
        Principal = "*"
        Action    = "secretsmanager:GetSecretValue"
        Resource = concat(
          [for secret in aws_secretsmanager_secret.application : secret.arn],
          local.notification_auxiliary_secret_arn == "" ? [] : [local.notification_auxiliary_secret_arn],
          local.notification_auxiliary_ca_secret_arn == "" ? [] : [local.notification_auxiliary_ca_secret_arn],
        )
        Condition = local.endpoint_account
      }]
    })
  }
}

resource "aws_security_group" "endpoint" {
  count       = local.endpoints ? 1 : 0
  name        = "${local.name}-aws-endpoints"
  description = "Private AWS interface endpoints"
  vpc_id      = local.vpc_id
}

resource "aws_vpc_security_group_ingress_rule" "endpoints_from_app" {
  for_each                     = local.endpoints ? local.services : toset([])
  description                  = "HTTPS from the ${each.key} workload"
  security_group_id            = aws_security_group.endpoint[0].id
  referenced_security_group_id = local.app_security_group_ids[each.key]
  ip_protocol                  = "tcp"
  from_port                    = 443
  to_port                      = 443
}

resource "aws_vpc_security_group_egress_rule" "app_to_endpoints" {
  for_each                     = local.endpoints ? local.services : toset([])
  description                  = "HTTPS to environment interface endpoints"
  security_group_id            = local.app_security_group_ids[each.key]
  referenced_security_group_id = aws_security_group.endpoint[0].id
  ip_protocol                  = "tcp"
  from_port                    = 443
  to_port                      = 443
}

resource "aws_vpc_security_group_ingress_rule" "ecs_instance_to_endpoints" {
  count                        = local.ec2 && local.endpoints ? 1 : 0
  description                  = "HTTPS from the ECS container instance"
  security_group_id            = aws_security_group.endpoint[0].id
  referenced_security_group_id = module.app_cluster.instance_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = 443
  to_port                      = 443
}

resource "aws_vpc_security_group_egress_rule" "ecs_instance_to_endpoints" {
  count                        = local.ec2 && local.endpoints ? 1 : 0
  description                  = "HTTPS to private AWS endpoints"
  security_group_id            = module.app_cluster.instance_security_group_id
  referenced_security_group_id = aws_security_group.endpoint[0].id
  ip_protocol                  = "tcp"
  from_port                    = 443
  to_port                      = 443
}

resource "aws_vpc_endpoint" "interface" {
  for_each            = local.endpoint_services
  vpc_id              = local.vpc_id
  service_name        = "com.amazonaws.${local.region}.${each.key}"
  vpc_endpoint_type   = "Interface"
  private_dns_enabled = true
  subnet_ids          = [for key, subnet in local.app_subnets : subnet.id if tonumber(key) < local.settings.endpoint_az_count]
  security_group_ids  = [aws_security_group.endpoint[0].id]
  policy              = lookup(local.endpoint_policies, each.key, null)
}

resource "aws_vpc_endpoint" "s3" {
  count             = local.active_runtime ? 1 : 0
  vpc_id            = local.vpc_id
  service_name      = "com.amazonaws.${local.region}.s3"
  vpc_endpoint_type = "Gateway"
  route_table_ids   = [local.app_route_table_id]
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = "*"
      Action    = "s3:GetObject"
      Resource  = "arn:aws:s3:::prod-${local.region}-starport-layer-bucket/*"
    }]
  })
}

resource "aws_vpc_endpoint" "dynamodb" {
  count             = local.active_runtime && local.notification_runtime_enabled ? 1 : 0
  vpc_id            = local.vpc_id
  service_name      = "com.amazonaws.${local.region}.dynamodb"
  vpc_endpoint_type = "Gateway"
  route_table_ids   = [local.app_route_table_id]
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = "*"
      Action    = ["dynamodb:DescribeTable", "dynamodb:GetItem", "dynamodb:PutItem", "dynamodb:Query", "dynamodb:UpdateItem"]
      Resource  = [aws_dynamodb_table.notification[0].arn, "${aws_dynamodb_table.notification[0].arn}/index/*"]
    }]
  })
}

resource "aws_vpc_security_group_egress_rule" "notification_to_dynamodb" {
  count             = local.active_runtime && local.notification_runtime_enabled ? 1 : 0
  description       = "Notification HTTPS egress to the DynamoDB gateway endpoint"
  security_group_id = local.app_security_group_ids["notification"]
  prefix_list_id    = aws_vpc_endpoint.dynamodb[0].prefix_list_id
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
}

resource "aws_vpc_security_group_egress_rule" "app_to_s3" {
  for_each          = local.active_runtime ? local.services : toset([])
  description       = "HTTPS to S3 for ECR image layers"
  security_group_id = local.app_security_group_ids[each.key]
  prefix_list_id    = aws_vpc_endpoint.s3[0].prefix_list_id
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
}
