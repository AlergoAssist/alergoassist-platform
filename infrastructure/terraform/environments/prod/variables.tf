variable "authorized_account_id" {
  description = "AWS account authorized for PROD. Supply explicitly and let the provider enforce account identity."
  type        = string

  validation {
    condition     = can(regex("^[0-9]{12}$", var.authorized_account_id))
    error_message = "authorized_account_id must be a twelve-digit AWS account ID."
  }
}

variable "bastion" {
  description = "Optional PROD-only administrative Bastion settings. Disabled by default."
  type = object({
    enabled               = optional(bool, false)
    az_id                 = optional(string, "use1-az2")
    subnet_cidr           = optional(string, "10.20.2.0/24")
    ami_id                = optional(string)
    instance_type         = optional(string, "t3.micro")
    key_name              = optional(string)
    admin_cidrs           = optional(list(string), [])
    instance_profile_name = optional(string)
  })
  default = {}
}

variable "deployment" {
  description = "Optional database, peering, workload, scaling and ingress settings."
  type = object({
    az_ids          = optional(list(string), ["use1-az1", "use1-az2"])
    request_peering = optional(bool, false)
    route_peering   = optional(bool, false)
    bastion_ip      = optional(string)
    ad = optional(object({
      hostname         = string
      ip               = string
      base_dn          = string
      user_search_base = optional(string, "")
    }))
    databases                     = optional(bool, false)
    database_isolation            = optional(string)
    database_class                = optional(string, "db.t4g.micro")
    database_multi_az             = optional(bool, false)
    database_allocated_storage    = optional(number, 20)
    database_backup_retention     = optional(number, 14)
    runtime                       = optional(string, "none")
    appointment_enabled           = optional(bool, false)
    consultation_enabled          = optional(bool, false)
    consultation_envoy_image      = optional(string, "envoyproxy/envoy:v1.31.0")
    consultation_grpc_server_name = optional(string, "consultation")
    start_fargate                 = optional(bool, false)
    start_ec2                     = optional(bool, false)
    qa_mode                       = optional(string, "active")
    fargate_scaling = optional(object({
      min_capacity  = optional(number)
      max_capacity  = optional(number)
      cpu_target    = optional(number, 60)
      memory_target = optional(number, 70)
    }), {})
    load_balancer = optional(object({
      certificate_arn = string
      tls_server_name = string
    }))
    http_api = optional(object({
      throttling_rate_limit  = optional(number, 25)
      throttling_burst_limit = optional(number, 50)
    }))
    prepare_http_api_endpoint = optional(bool, false)
    cors_allowed_origins      = optional(list(string), [])
    private_endpoints         = optional(bool, false)
    nat_gateway               = optional(bool, false)
    flow_log_role_arn         = optional(string)
    log_kms_key_arn           = optional(string)
    secret_kms_key_arn        = optional(string)
    dns_suffix                = optional(string)
    endpoint_az_count         = optional(number, 1)
    images = optional(map(object({
      repository = string
      digest     = string
    })), {})
    execution_role_arns         = optional(map(string), {})
    allow_shared_execution_role = optional(bool, false)
    ec2 = optional(object({
      ami_id        = string
      instance_type = optional(string, "t3.medium")
      min_size      = optional(number, 1)
      desired_size  = optional(number, 1)
      max_size      = optional(number, 1)
      task_cpu      = optional(map(number), {})
      task_memory   = optional(map(number), {})
    }))
  })
  default = {}
}
