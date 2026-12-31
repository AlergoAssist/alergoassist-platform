variable "name" {
  type = string
}

variable "account_id" {
  type = string
}

variable "runtime_account_id" {
  description = "AWS account hosting the runtime ECR repositories. Defaults to Shared for QA and the environment account for PROD."
  type        = string
  default     = null

  validation {
    condition     = var.runtime_account_id == null || can(regex("^[0-9]{12}$", var.runtime_account_id))
    error_message = "runtime_account_id must be a twelve-digit AWS account ID when provided."
  }
}

variable "bastion" {
  description = "Optional environment-local administrative Bastion. Disabled by default."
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

variable "cidr" {
  type = string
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
    databases                            = optional(bool, false)
    database_isolation                   = optional(string)
    database_class                       = optional(string, "db.t4g.micro")
    database_multi_az                    = optional(bool, false)
    database_allocated_storage           = optional(number, 20)
    database_backup_retention            = optional(number, 14)
    runtime                              = optional(string, "none")
    appointment_enabled                  = optional(bool, false)
    notification_enabled                 = optional(bool, false)
    notification_deployable              = optional(bool, false)
    notification_messaging_enabled       = optional(bool, false)
    notification_contact_enabled         = optional(bool, false)
    notification_mail_enabled            = optional(bool, false)
    notification_mail_secret_arn         = optional(string, "")
    notification_smtp_host               = optional(string, "localhost")
    notification_smtp_port               = optional(number, 1025)
    notification_smtp_auth               = optional(bool, false)
    notification_smtp_starttls           = optional(bool, false)
    notification_mail_allowed_recipient  = optional(string, "")
    notification_service_principal_id    = optional(string, "")
    notification_auxiliary_secret_arn    = optional(string, "")
    notification_auxiliary_ca_secret_arn = optional(string, "")
    notification_auxiliary_host = optional(object({
      enabled               = optional(bool, false)
      ami_id                = optional(string, "")
      instance_type         = optional(string, "t3.large")
      instance_profile_name = optional(string, "")
      ebs_size_gib          = optional(number, 100)
      private_dns_zone_id   = optional(string, "")
      private_dns_name      = optional(string, "")
    }), {})
    consultation_enabled          = optional(bool, false)
    consultation_deployable       = optional(bool, false)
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
      certificate_arn = optional(string)
      tls_server_name = optional(string)
      internal_alb_discovery = optional(object({
        certificate_arns = map(string)
      }))
      qa_pages = optional(object({
        discovery_certificate_arns = map(string)
        use_alb_discovery          = optional(bool, false)
        enable_execute_api         = optional(bool, false)
      }))
      academic_http_api = optional(bool, false)
    }))
    http_api = optional(object({
      throttling_rate_limit  = optional(number, 25)
      throttling_burst_limit = optional(number, 50)
      nlb_tls_server_names   = optional(map(string), {})
    }))
    custom_domain = optional(object({
      domain_name        = string
      certificate_arn    = string
      truststore_uri     = string
      truststore_version = string
    }))
    cors_allowed_origins        = optional(list(string), [])
    prepare_http_api_endpoint   = optional(bool, false)
    private_endpoints           = optional(bool, false)
    nat_gateway                 = optional(bool, false)
    flow_log_role_arn           = optional(string)
    log_kms_key_arn             = optional(string)
    secret_kms_key_arn          = optional(string)
    dns_suffix                  = optional(string)
    patient_identity_private_ca = optional(bool, false)
    identity_bootstrap = optional(object({
      enabled    = optional(bool, false)
      first_name = optional(string, "")
      last_name  = optional(string, "")
      email      = optional(string, "")
      username   = optional(string, "")
    }), {})
    private_nlb_discovery = optional(bool, false)
    private_nlb_state     = optional(string, "attached")
    endpoint_az_count     = optional(number, 1)
    images = optional(map(object({
      repository = string
      digest     = string
    })), {})
    execution_role_arns         = optional(map(string), {})
    task_role_arns              = optional(map(string), {})
    allow_shared_execution_role = optional(bool, false)
    instance_profile_name       = optional(string)
    ec2 = optional(object({
      ami_id                = string
      instance_type         = optional(string, "t3.medium")
      root_volume_encrypted = optional(bool, true)
      min_size              = optional(number, 1)
      desired_size          = optional(number, 1)
      max_size              = optional(number, 1)
      task_cpu              = optional(map(number), {})
      task_memory           = optional(map(number), {})
    }))
  })
  default = {}
}

variable "qa_pages_origin_secret" {
  description = "QA Pages origin header value. Pass through a protected environment variable."
  type        = string
  sensitive   = true
  default     = null

  validation {
    condition     = var.qa_pages_origin_secret == null || can(regex("^[0-9a-f]{64}$", var.qa_pages_origin_secret))
    error_message = "Use a 32-byte random QA origin secret encoded as lowercase hexadecimal."
  }
}
