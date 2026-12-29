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
  managed_parameters = {
    for key, parameter in var.parameters : key => parameter
    if parameter.enabled
  }
}

resource "aws_ssm_parameter" "contract" {
  for_each = local.managed_parameters

  name        = "/alergoassist/${var.environment}/${each.key}"
  description = "Non-sensitive AlergoAssist deployment reference for ${each.key}."
  type        = "String"
  value       = each.value.value
  overwrite   = true
  tags = {
    Project     = "AlergoAssist"
    Environment = var.environment
    ManagedBy   = "Terraform"
    Contract    = "infrastructure"
  }
}

output "parameter_names" {
  description = "SSM parameter names published for the environment contract."
  value       = { for key, parameter in aws_ssm_parameter.contract : key => parameter.name }
}
