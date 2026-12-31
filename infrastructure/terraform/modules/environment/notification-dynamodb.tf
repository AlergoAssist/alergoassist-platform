resource "aws_dynamodb_table" "notification" {
  count        = local.settings.notification_enabled ? 1 : 0
  name         = "alergoassist-${var.name}-notifications"
  billing_mode = "PAY_PER_REQUEST"
  hash_key     = "pk"
  range_key    = "sk"

  attribute {
    name = "pk"
    type = "S"
  }
  attribute {
    name = "sk"
    type = "S"
  }
  attribute {
    name = "unreadPk"
    type = "S"
  }
  attribute {
    name = "unreadSk"
    type = "S"
  }
  attribute {
    name = "historyPk"
    type = "S"
  }
  attribute {
    name = "historySk"
    type = "S"
  }
  attribute {
    name = "duePk"
    type = "S"
  }
  attribute {
    name = "dueSk"
    type = "S"
  }
  attribute {
    name = "deliveryPk"
    type = "S"
  }
  attribute {
    name = "deliverySk"
    type = "S"
  }

  global_secondary_index {
    name            = "UnreadIndex"
    hash_key        = "unreadPk"
    range_key       = "unreadSk"
    projection_type = "ALL"
  }

  global_secondary_index {
    name            = "HistoryIndex"
    hash_key        = "historyPk"
    range_key       = "historySk"
    projection_type = "ALL"
  }

  global_secondary_index {
    name            = "ReminderDueIndex"
    hash_key        = "duePk"
    range_key       = "dueSk"
    projection_type = "ALL"
  }

  global_secondary_index {
    name            = "DeliveryIndex"
    hash_key        = "deliveryPk"
    range_key       = "deliverySk"
    projection_type = "ALL"
  }

  server_side_encryption { enabled = true }
  point_in_time_recovery { enabled = true }
  deletion_protection_enabled = true

  tags = {
    Project     = "AlergoAssist"
    Environment = var.name
    Service     = "notification"
    ManagedBy   = "Terraform"
  }
}

data "aws_iam_role" "notification_task" {
  count = local.notification_runtime_enabled && contains(keys(local.settings.task_role_arns), "notification") && !local.notification_uses_shared_lab_role ? 1 : 0
  name  = element(split("/", local.settings.task_role_arns["notification"]), length(split("/", local.settings.task_role_arns["notification"])) - 1)
}

resource "aws_iam_role_policy" "notification_dynamodb" {
  count = local.notification_runtime_enabled && contains(keys(local.settings.task_role_arns), "notification") && !local.notification_uses_shared_lab_role ? 1 : 0
  name  = "${local.name}-notification-dynamodb"
  role  = data.aws_iam_role.notification_task[0].name

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect = "Allow"
      Action = ["dynamodb:DescribeTable", "dynamodb:GetItem", "dynamodb:PutItem", "dynamodb:Query", "dynamodb:UpdateItem"]
      Resource = [
        aws_dynamodb_table.notification[0].arn,
        "${aws_dynamodb_table.notification[0].arn}/index/*",
      ]
    }]
  })
}
