variable "name" {
  type = string
}

variable "region" {
  type = string
}

variable "enabled" {
  type = bool
}

variable "active" {
  type = bool
}

variable "subnet_ids" {
  type = list(string)
}

variable "vpc_id" {
  type = string
}

variable "security_group_ids" {
  type = map(string)
}

variable "task_execution_role_arns" {
  type    = map(string)
  default = {}
}

variable "task_role_arns" {
  type    = map(string)
  default = {}
}

variable "placement_constraints" {
  description = "Optional ECS memberOf expressions by workload."
  type        = map(list(string))
  default     = {}
}

variable "workloads" {
  type = any
}

variable "target_group_arns" {
  type    = map(string)
  default = {}
}

variable "discovery_service_arns" {
  type    = map(string)
  default = {}
}

variable "ami_id" {
  type    = string
  default = null
}

variable "instance_type" {
  type    = string
  default = "t3.medium"
}

variable "min_size" {
  type    = number
  default = 1
}

variable "desired_size" {
  type    = number
  default = 1
}

variable "max_size" {
  type    = number
  default = 1
}

variable "task_cpu" {
  type    = map(number)
  default = {}
}

variable "task_memory" {
  type    = map(number)
  default = {}
}

variable "task_count" {
  type    = number
  default = 1
}

variable "log_group_arns" {
  type    = map(string)
  default = {}
}

variable "secret_arns" {
  type    = map(string)
  default = {}
}

variable "ecr_repository_arns" {
  type    = list(string)
  default = []
}

variable "environment_name" {
  type = string
}

variable "instance_profile_name" {
  description = "Existing EC2 instance profile to reuse instead of creating a managed profile."
  type        = string
  default     = null
  nullable    = true
}

variable "root_volume_encrypted" {
  description = "Encrypt the ephemeral ECS host root volume. Keep enabled outside restricted QA labs."
  type        = bool
  default     = true
}
