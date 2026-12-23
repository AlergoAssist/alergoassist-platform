terraform {
  required_version = ">= 1.10, < 2.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = ">= 6.0, < 7.0"
    }
  }
}

variable "name" {
  type = string
}

variable "is_prod" {
  type = bool
}

variable "vpc_id" {
  type = string
}

variable "subnet_ids" {
  type = list(string)
}

variable "app_groups" {
  type = map(string)
}

variable "bastion_ip" {
  type     = string
  nullable = true
}

variable "physical" {
  type = bool
}

variable "instance_class" {
  type = string
}

variable "multi_az" {
  type = bool
}

variable "allocated_storage" {
  type = number

  validation {
    condition     = var.allocated_storage >= 20 && floor(var.allocated_storage) == var.allocated_storage
    error_message = "allocated_storage must be a whole number of at least 20 GiB."
  }
}

variable "backup_retention_period" {
  type = number

  validation {
    condition     = var.backup_retention_period >= 0 && var.backup_retention_period <= 35 && floor(var.backup_retention_period) == var.backup_retention_period
    error_message = "backup_retention_period must be a whole number between 0 and 35 days."
  }
}

variable "log_kms_key_arn" {
  type     = string
  nullable = true
}

locals {
  instances = var.physical ? toset(keys(var.app_groups)) : toset(["shared"])
  placement = { for service in keys(var.app_groups) : service => var.physical ? service : "shared" }
  log_types = ["postgresql", "upgrade"]
}

resource "aws_db_subnet_group" "this" {
  name       = var.name
  subnet_ids = var.subnet_ids
}

resource "aws_db_parameter_group" "this" {
  name   = "${var.name}-postgres16"
  family = "postgres16"

  parameter {
    # Match the existing QA parameter's apply method while keeping TLS required.
    name         = "rds.force_ssl"
    value        = "1"
    apply_method = var.is_prod ? "immediate" : "pending-reboot"
  }

  parameter {
    name  = "log_statement"
    value = "none"
  }

  parameter {
    name  = "log_min_error_statement"
    value = "panic"
  }

  parameter {
    name  = "log_parameter_max_length_on_error"
    value = "0"
  }
}

resource "aws_security_group" "db" {
  for_each    = local.instances
  name        = "${var.name}-db-${each.key}"
  description = "Private PostgreSQL for ${each.key}"
  vpc_id      = var.vpc_id
  egress      = []
}

resource "aws_vpc_security_group_ingress_rule" "from_app" {
  for_each                     = local.placement
  description                  = "PostgreSQL TLS from the ${each.key} service"
  security_group_id            = aws_security_group.db[each.value].id
  referenced_security_group_id = var.app_groups[each.key]
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
}

resource "aws_vpc_security_group_egress_rule" "to_db" {
  for_each                     = local.placement
  description                  = "PostgreSQL TLS to the service database"
  security_group_id            = var.app_groups[each.key]
  referenced_security_group_id = aws_security_group.db[each.value].id
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
}

resource "aws_vpc_security_group_ingress_rule" "from_bastion" {
  for_each          = var.bastion_ip == null ? toset([]) : local.instances
  description       = "PostgreSQL TLS from the approved Shared Bastion"
  security_group_id = aws_security_group.db[each.key].id
  cidr_ipv4         = "${var.bastion_ip}/32"
  ip_protocol       = "tcp"
  from_port         = 5432
  to_port           = 5432
}

resource "aws_cloudwatch_log_group" "postgres" {
  for_each = toset(flatten([
    for instance in local.instances : [
      for log_type in local.log_types : "/aws/rds/instance/${var.name}-${instance}/${log_type}"
    ]
  ]))
  name              = each.key
  retention_in_days = var.is_prod ? 30 : 7
  kms_key_id        = var.log_kms_key_arn
}

resource "aws_db_instance" "postgres" {
  for_each                              = local.instances
  identifier                            = "${var.name}-${each.key}"
  engine                                = "postgres"
  engine_version                        = "16"
  engine_lifecycle_support              = "open-source-rds-extended-support-disabled"
  instance_class                        = var.instance_class
  multi_az                              = var.multi_az
  allocated_storage                     = var.allocated_storage
  storage_type                          = "gp3"
  storage_encrypted                     = true
  username                              = "alergo_admin"
  manage_master_user_password           = true
  db_subnet_group_name                  = aws_db_subnet_group.this.name
  parameter_group_name                  = aws_db_parameter_group.this.name
  vpc_security_group_ids                = [aws_security_group.db[each.key].id]
  publicly_accessible                   = false
  auto_minor_version_upgrade            = true
  backup_retention_period               = var.backup_retention_period
  enabled_cloudwatch_logs_exports       = local.log_types
  database_insights_mode                = "standard"
  performance_insights_enabled          = true
  performance_insights_retention_period = 7
  copy_tags_to_snapshot                 = true
  deletion_protection                   = true
  skip_final_snapshot                   = false
  final_snapshot_identifier             = "${var.name}-${each.key}-final"

  lifecycle {
    prevent_destroy = true
  }

  depends_on = [aws_cloudwatch_log_group.postgres]
}

output "services" {
  value = {
    for service, instance in local.placement : service => {
      host = aws_db_instance.postgres[instance].address
      name = "${service}_db"
      user = "${service}_app"
    }
  }
}

output "admin_secrets" {
  value = {
    for instance, db in aws_db_instance.postgres : instance => db.master_user_secret[0].secret_arn
  }
}

output "instance_ids" {
  value = { for instance, db in aws_db_instance.postgres : instance => db.identifier }
}

output "logical_database_contract" {
  description = "Non-secret logical database and role contract. Creation and grants require an approved private PostgreSQL bootstrap operator."
  value = {
    for service, instance in local.placement : service => {
      instance = instance
      database = "${service}_db"
      role     = "${service}_app"
    }
  }
}
