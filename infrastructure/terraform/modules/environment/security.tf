module "database" {
  source                  = "../database"
  count                   = local.settings.databases ? 1 : 0
  name                    = local.name
  is_prod                 = var.name == "prod"
  vpc_id                  = module.network.vpc_id
  subnet_ids              = values(module.network.data_subnet_ids)
  app_groups              = { for service, group in module.security.app_security_group_ids : service => group if service != "notification" }
  bastion_ip              = local.settings.bastion_ip
  physical                = local.isolation == "physical"
  instance_class          = local.settings.database_class
  multi_az                = local.settings.database_multi_az
  allocated_storage       = local.settings.database_allocated_storage
  backup_retention_period = local.settings.database_backup_retention
  log_kms_key_arn         = local.settings.log_kms_key_arn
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
  vpc_id                   = module.network.vpc_id
  traffic_type             = "REJECT"
  max_aggregation_interval = 600
  log_destination_type     = "cloud-watch-logs"
  log_destination          = aws_cloudwatch_log_group.flow[0].arn
  iam_role_arn             = local.settings.flow_log_role_arn
}
