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
  settings                            = var.deployment
  region                              = "us-east-1"
  name                                = "alergoassist-${var.name}"
  shared_account                      = "763348635102"
  runtime_account                     = coalesce(var.runtime_account_id, var.name == "prod" ? var.account_id : local.shared_account)
  shared_vpc                          = "vpc-08123a133190500c0"
  shared_cidr                         = "172.31.0.0/16"
  appointment_enabled                 = local.settings.appointment_enabled || contains(keys(local.settings.images), "appointment")
  consultation_enabled                = var.name == "qa" && local.settings.consultation_enabled
  notification_runtime_enabled        = local.settings.notification_enabled && local.settings.notification_deployable
  notification_uses_shared_lab_role   = var.name == "qa" && local.settings.allow_shared_execution_role && try(local.settings.task_role_arns.notification, "") == "arn:aws:iam::${var.account_id}:role/LabRole"
  notification_auxiliary_host_enabled = local.ec2 && try(local.settings.notification_auxiliary_host.enabled, false)
  notification_auxiliary_enabled      = local.notification_runtime_enabled && local.runtime_active && local.notification_auxiliary_host_enabled
  services = toset(concat(
    ["identity", "patient"],
    local.appointment_enabled ? ["appointment"] : [],
    local.notification_runtime_enabled ? ["notification"] : [],
    local.consultation_enabled ? ["consultation"] : [],
  ))
  runtime_services = toset([
    for service in local.services : service
    if service != "consultation" || local.settings.consultation_deployable
  ])
  active_runtime = local.settings.runtime != "none"
  runtime_active = local.settings.runtime == "fargate" ? local.settings.start_fargate && (var.name != "qa" || local.settings.qa_mode == "active") : local.settings.runtime == "ec2" ? local.settings.start_ec2 && (var.name != "qa" || local.settings.qa_mode == "active") : false
  fargate        = local.settings.runtime == "fargate"
  ec2            = local.settings.runtime == "ec2"
  nat_active     = var.name == "qa" && local.ec2 && local.runtime_active && local.settings.nat_gateway
  endpoints      = local.active_runtime && local.settings.private_endpoints
  isolation      = coalesce(local.settings.database_isolation, var.name == "prod" ? "physical" : "logical")
  namespace      = local.active_runtime ? "${var.name}.${coalesce(local.settings.dns_suffix, "invalid")}" : null

  vpc_id                 = module.network.vpc_id
  app_route_table_id     = module.network.app_route_table_id
  data_route_table_id    = module.network.data_route_table_id
  app_security_group_ids = module.security.app_security_group_ids
  app_subnets = {
    for key, id in module.network.app_subnet_ids : key => {
      id         = id
      cidr_block = module.network.app_subnet_cidrs[key]
    }
  }
  data_subnets = {
    for key, id in module.network.data_subnet_ids : key => {
      id         = id
      cidr_block = module.network.data_subnet_cidrs[key]
    }
  }

  subnets = {
    for index, az in local.settings.az_ids : tostring(index) => {
      az   = az
      app  = cidrsubnet(var.cidr, 8, index + 10)
      data = cidrsubnet(var.cidr, 8, index + 20)
    }
  }
  valid_domain        = "^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$"
  public_dns_name     = "([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}"
  academic_web_origin = "http://alergoassist-${var.name}-web-${var.account_id}.s3-website-us-east-1.amazonaws.com"
  cors_origins = distinct(concat(
    local.settings.cors_allowed_origins,
    local.academic_http_api ? [local.academic_web_origin] : [],
  ))
  published_images = {
    identity = {
      repository = "alergoassist/identity-service"
      digest     = "sha256:5d31978be011bbb0439700d63c0d762d8544a4feccd30e60028f307db19a67c3"
    }
    patient = {
      repository = "alergoassist/patient-service"
      digest     = "sha256:2e378f3a8ff04a428ccd8c00370111ceac181994b004bdd2f16dc05b2b88702a"
    }
  }
  raw_images = length(local.settings.images) == 0 ? local.published_images : local.settings.images
  images = {
    for service, image in local.raw_images : service => image
    if service != "consultation" || local.settings.consultation_deployable
  }
}

resource "terraform_data" "guardrails" {
  lifecycle {
    precondition {
      condition     = length(local.settings.az_ids) >= 2 && length(local.settings.az_ids) <= 3 && length(distinct(local.settings.az_ids)) == length(local.settings.az_ids) && (var.name == "prod" || length(local.settings.az_ids) == 2) && alltrue([for az in local.settings.az_ids : can(regex("^use1-az[0-9]+$", az))])
      error_message = "Choose two AZs for QA or two/three distinct us-east-1 AZs for PROD."
    }
    precondition {
      condition     = contains(["active", "inactive"], local.settings.qa_mode) && (var.name == "qa" || local.settings.qa_mode == "active")
      error_message = "qa_mode must be active or inactive for QA, and active for PROD."
    }
    precondition {
      condition     = contains(["none", "fargate", "ec2"], local.settings.runtime) && contains(["physical", "logical"], local.isolation)
      error_message = "Select a supported runtime and database isolation mode."
    }
    precondition {
      condition     = var.name != "qa" || local.isolation == "logical"
      error_message = "QA uses one shared physical RDS instance with logical database and role isolation."
    }
    precondition {
      condition     = var.name != "qa" || !local.settings.database_multi_az
      error_message = "QA RDS is Single-AZ in this phase; enable Multi-AZ only for the approved PROD profile."
    }
    precondition {
      condition = (
        local.settings.database_allocated_storage >= 20 &&
        floor(local.settings.database_allocated_storage) == local.settings.database_allocated_storage &&
        local.settings.database_backup_retention >= 0 &&
        local.settings.database_backup_retention <= 35 &&
        floor(local.settings.database_backup_retention) == local.settings.database_backup_retention
      )
      error_message = "Database storage must be a whole number of at least 20 GiB and backup retention must be 0..35 whole days."
    }
    precondition {
      condition     = (!local.settings.route_peering || local.settings.request_peering) && (local.settings.ad == null || local.settings.route_peering) && (local.settings.bastion_ip == null || local.settings.route_peering)
      error_message = "Enable peering routes only after acceptance. AD and Bastion require peering routes."
    }
    precondition {
      condition = alltrue([
        for ip in compact([local.settings.bastion_ip, try(local.settings.ad.ip, null)]) :
        try(cidrhost("${ip}/32", 0) == ip && cidrhost("${ip}/16", 0) == cidrhost(local.shared_cidr, 0), false)
      ]) && (local.settings.ad == null || can(regex(local.valid_domain, try(local.settings.ad.hostname, ""))))
      error_message = "Shared hosts must use single private IPv4 addresses inside the Shared VPC, and AD requires a DNS hostname."
    }
    precondition {
      condition = contains([1, 2], local.settings.endpoint_az_count) && (
        !local.settings.private_endpoints || local.active_runtime
      ) && (!local.runtime_active || local.ec2 || (local.fargate && local.endpoints))
      error_message = "Select one or two endpoint AZs. Private endpoints require a runtime and starting Fargate requires its endpoints."
    }
    precondition {
      condition     = !local.runtime_active || local.ec2 || var.name != "prod" || local.settings.endpoint_az_count == 2
      error_message = "Active PROD Fargate requires workloads and AWS interface endpoints in both Availability Zones."
    }
    precondition {
      condition     = !local.ec2 || !local.runtime_active || local.settings.private_endpoints || local.nat_active
      error_message = "Active ECS on EC2 requires private AWS endpoints or the explicit QA NAT profile."
    }
    precondition {
      condition = !local.settings.database_multi_az || (
        local.settings.databases && (var.name != "prod" || local.isolation == "physical")
      )
      error_message = "Multi-AZ requires databases. Use dedicated instances for each enabled service in PROD."
    }
    precondition {
      condition = !local.settings.identity_bootstrap.enabled || alltrue([
        for value in [
          local.settings.identity_bootstrap.first_name,
          local.settings.identity_bootstrap.last_name,
          local.settings.identity_bootstrap.email,
          local.settings.identity_bootstrap.username,
        ] : trimspace(value) != ""
      ])
      error_message = "Enabled Identity bootstrap requires first name, last name, email and application username."
    }
    precondition {
      condition = local.scaling_min >= local.task_baseline && local.scaling_max >= local.scaling_min && (
        floor(local.scaling_min) == local.scaling_min && floor(local.scaling_max) == local.scaling_max
        ) && alltrue([
          for target in values(local.scaling_metrics) : target > 0 && target <= 100
      ])
      error_message = "Use whole task limits at or above the environment baseline, with maximum at least minimum and utilization targets in (0, 100]."
    }
    precondition {
      condition = (local.settings.http_api == null || local.gateway) && !(local.gateway_alb && local.gateway_nlb) && (!local.load_balancer || local.http_ingress || local.internal_alb_discovery || (
        (local.fargate || local.ec2) && can(regex(local.valid_domain, local.settings.load_balancer.tls_server_name)) &&
        can(regex("^arn:aws:acm:${local.region}:${var.account_id}:certificate/[a-f0-9-]{36}$", local.settings.load_balancer.certificate_arn))
      ))
      error_message = "The HTTP API requires one ingress: the attached QA NLB, an approved academic QA HTTP ALB listener, or an ALB with a same-account ACM certificate in us-east-1."
    }
    precondition {
      condition = !local.internal_alb_discovery || !local.runtime_active || (
        var.name == "qa" && local.ec2 && !local.qa_pages &&
        toset(keys(local.internal_alb_discovery_settings.certificate_arns)) == local.runtime_services &&
        alltrue([for arn in values(local.internal_alb_discovery_settings.certificate_arns) :
          can(regex("^arn:aws:acm:${local.region}:${var.account_id}:certificate/[a-f0-9-]{36}$", arn))
        ])
      )
      error_message = "Internal ALB discovery requires active QA ECS EC2, no QA Pages, and one same-account ACM certificate ARN per runtime service."
    }
    precondition {
      condition     = !local.internal_alb_discovery || local.settings.http_api == null || local.academic_http_api
      error_message = "Internal ALB discovery remains independent from API Gateway unless the QA academic HTTP API profile is explicitly enabled."
    }
    precondition {
      condition     = !local.academic_http_api || (var.name == "qa" && local.load_balancer && local.settings.http_api != null)
      error_message = "The academic HTTP API profile is limited to QA and requires the existing ALB and HTTP API configuration."
    }
    precondition {
      condition = !local.qa_pages || try(
        var.name == "qa" && local.private_nlb_discovery && local.settings.bastion_ip != null &&
        local.settings.http_api != null && var.qa_pages_origin_secret != null &&
        contains(local.settings.cors_allowed_origins, "https://alergoassist-qa.pages.dev") &&
        toset(keys(local.qa_pages_settings.discovery_certificate_arns)) == local.services &&
        alltrue([for arn in values(local.qa_pages_settings.discovery_certificate_arns) :
          can(regex("^arn:aws:acm:${local.region}:${var.account_id}:certificate/[a-f0-9-]{36}$", arn))
        ]), false
      )
      error_message = "QA Pages requires private CA discovery in QA, the Bastion address, HTTP API, the Pages browser origin, an origin secret and same-account ACM certificates for every enabled service."
    }
    precondition {
      condition = !local.gateway || try(
        local.settings.http_api.throttling_rate_limit > 0 && local.settings.http_api.throttling_burst_limit > 0 &&
        floor(local.settings.http_api.throttling_burst_limit) == local.settings.http_api.throttling_burst_limit,
        false
      )
      error_message = "Set a positive HTTP API throttling rate and a positive whole-number burst limit."
    }
    precondition {
      condition = !local.gateway_nlb || (
        toset(keys(local.gateway_tls_server_names)) == local.services &&
        length(distinct(values(local.gateway_tls_server_names))) == length(local.services) &&
        alltrue([for hostname in values(local.gateway_tls_server_names) : try(
          length(hostname) <= 253 && can(regex("^${local.public_dns_name}$", hostname)) &&
          !can(regex("\\.(internal|local|test|localhost|invalid|example|onion)$", hostname)),
          false
        )])
      )
      error_message = "QA NLB ingress requires a distinct publicly certifiable TLS server name for every enabled service."
    }
    precondition {
      condition     = !local.settings.consultation_deployable || !local.gateway_nlb
      error_message = "Consultation gRPC-Web routing requires the ALB ingress; the existing private NLB gateway exposes native service ports only."
    }
    precondition {
      condition = !local.notification_runtime_enabled || (
        local.settings.databases && trimspace(local.settings.notification_service_principal_id) != "" &&
        contains(keys(local.settings.task_role_arns), "notification")
      )
      error_message = "Notification requires the opt-in DynamoDB table, technical principal and task role."
    }
    precondition {
      condition     = (!local.settings.notification_messaging_enabled && !local.settings.notification_contact_enabled && !local.settings.notification_mail_enabled) || local.notification_runtime_enabled
      error_message = "Notification messaging, contact and mail flags require notification_deployable=true."
    }
    precondition {
      condition = !local.settings.notification_mail_enabled || (
        can(regex("^arn:aws:secretsmanager:${local.region}:[0-9]{12}:secret:[A-Za-z0-9/_+=.@-]+$", trimspace(local.settings.notification_mail_secret_arn))) &&
        trimspace(local.settings.notification_mail_allowed_recipient) != "" &&
        local.settings.notification_smtp_auth && local.settings.notification_smtp_starttls
      )
      error_message = "Enabling Notification mail requires a dedicated SMTP secret ARN, a single allowed recipient, authentication and STARTTLS."
    }
    precondition {
      condition     = !local.settings.notification_deployable || local.settings.notification_enabled
      error_message = "notification_deployable requires notification_enabled=true."
    }
    precondition {
      condition = !try(local.settings.notification_auxiliary_host.enabled, false) || (
        local.notification_auxiliary_host_enabled &&
        can(regex("^ami-[a-f0-9]{17}$", local.settings.notification_auxiliary_host.ami_id)) &&
        trimspace(local.settings.notification_auxiliary_host.instance_profile_name) != "" &&
        can(regex("^Z[A-Z0-9]+$", local.settings.notification_auxiliary_host.private_dns_zone_id)) &&
        trimspace(local.settings.notification_auxiliary_host.private_dns_name) != ""
      )
      error_message = "Notification auxiliary host requires EC2 mode, an approved AMI/profile and an explicit existing private DNS zone/name."
    }
    precondition {
      condition = !local.notification_auxiliary_host_enabled || can(regex(
        "^arn:aws:secretsmanager:${local.region}:[0-9]{12}:secret:[A-Za-z0-9/_+=.@-]+$",
        local.settings.notification_auxiliary_secret_arn,
      ))
      error_message = "The auxiliary runtime secret ARN is required when the host is enabled; secret values must remain outside Terraform."
    }
    precondition {
      condition = !local.notification_auxiliary_enabled || !local.settings.notification_messaging_enabled || can(regex(
        "^arn:aws:secretsmanager:${local.region}:[0-9]{12}:secret:[A-Za-z0-9/_+=.@-]+$",
        trimspace(try(local.settings.notification_auxiliary_ca_secret_arn, "")),
      ))
      error_message = "Enabling Notification messaging on the auxiliary host requires a dedicated secret ARN containing qa_ca_pem; the secret value remains outside Terraform."
    }
    precondition {
      condition = (var.name == "qa" || length(local.cors_origins) == 0) && alltrue([
        for origin in local.cors_origins :
        can(regex("^https://${local.public_dns_name}$", origin)) ||
        (local.academic_http_api && origin == local.academic_web_origin)
      ])
      error_message = "QA CORS requires explicit HTTPS browser origins on the default port, without paths or wildcards."
    }
    precondition {
      condition = local.settings.custom_domain == null || (
        local.gateway_nlb &&
        can(regex("^${local.public_dns_name}$", local.settings.custom_domain.domain_name)) &&
        can(regex("^arn:aws:acm:${local.region}:${var.account_id}:certificate/[a-f0-9-]{36}$", local.settings.custom_domain.certificate_arn)) &&
        can(regex("^s3://[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]/[A-Za-z0-9_./-]+\\.pem$", local.settings.custom_domain.truststore_uri)) &&
        try(trimspace(local.settings.custom_domain.truststore_version) != "" && local.settings.custom_domain.truststore_version != "null", false)
      )
      error_message = "The Regional domain requires QA NLB ingress, a valid hostname, same-account ACM in us-east-1 and a versioned S3 mTLS truststore."
    }
    precondition {
      condition     = !local.gateway || length(setsubtract(local.gateway_az_ids, local.gateway_supported_az_ids)) == 0
      error_message = "Choose ingress Availability Zone IDs supported by API Gateway VPC Link V2 in us-east-1."
    }
    precondition {
      condition = alltrue([
        for key in compact([local.settings.log_kms_key_arn, local.settings.secret_kms_key_arn]) :
        can(regex("^arn:aws:kms:${local.region}:${var.account_id}:key/([a-f0-9-]{36}|mrk-[a-f0-9]{32})$", key))
        ]) && (local.settings.flow_log_role_arn == null || can(regex(
          "^arn:aws:iam::${var.account_id}:role/[A-Za-z0-9_+=,.@/-]+$", local.settings.flow_log_role_arn
      )))
      error_message = "Use existing same-account KMS key and Flow Logs role ARNs in the approved region."
    }
    precondition {
      condition = !local.active_runtime || (
        local.settings.databases && can(regex(local.valid_domain, local.settings.dns_suffix)) &&
        toset(keys(local.images)) == local.runtime_services &&
        alltrue([for image in values(local.images) :
          can(regex("^[a-z0-9]+([._/-][a-z0-9]+)*$", image.repository)) && can(regex("^sha256:[a-f0-9]{64}$", image.digest))
        ]) && length(distinct([for image in values(local.images) : image.repository])) == length(local.runtime_services)
      )
      error_message = "A runtime requires databases, a valid DNS suffix and one distinct runtime ECR repository with a pinned SHA-256 digest per enabled service."
    }
    precondition {
      condition     = !local.settings.patient_identity_private_ca || (var.name == "qa" && (local.fargate || local.ec2))
      error_message = "The Patient private CA truststore is available only for QA Fargate or EC2."
    }
    precondition {
      condition     = !local.settings.private_nlb_discovery || (var.name == "qa" && local.fargate && local.settings.patient_identity_private_ca)
      error_message = "Private NLB discovery requires QA Fargate with the Patient private CA truststore."
    }
    precondition {
      condition     = !local.consultation_enabled || local.appointment_enabled
      error_message = "Consultation requires Appointment in the same environment."
    }
    precondition {
      condition = !local.settings.consultation_deployable || !local.active_runtime || (
        contains(keys(local.images), "consultation") &&
        can(regex("^sha256:[a-f0-9]{64}$", local.images.consultation.digest))
      )
      error_message = "An active Consultation runtime requires an explicit immutable SHA-256 image digest."
    }
    precondition {
      condition     = !contains(keys(local.settings.images), "consultation") || var.name == "qa"
      error_message = "Consultation infrastructure is prepared for QA only until its production block is approved."
    }
    precondition {
      condition = (
        contains(["attached", "detached", "removed"], local.settings.private_nlb_state) &&
        (local.settings.private_nlb_state == "attached" || (local.private_nlb_discovery && (
          local.qa_alb_discovery || (!local.qa_pages && !local.settings.start_fargate)
        )))
      )
      error_message = "Detach or remove the NLB only at zero capacity in the legacy profile or after selecting ALB discovery in QA Pages."
    }
    precondition {
      condition = (local.fargate || local.ec2) ? (
        toset(keys(local.settings.execution_role_arns)) == local.runtime_services &&
        alltrue([for arn in values(local.settings.execution_role_arns) :
          can(regex("^arn:aws:iam::${var.account_id}:role/[A-Za-z0-9_+=,.@/-]+$", arn))
        ])
      ) : length(local.settings.execution_role_arns) == 0
      error_message = "Fargate and EC2 require a pre-existing, same-account execution role ARN for each service."
    }
    precondition {
      condition = (!local.settings.allow_shared_execution_role || var.name == "qa") && (
        (!local.fargate && !local.ec2) || length(distinct(values(local.settings.execution_role_arns))) == length(local.runtime_services) || local.settings.allow_shared_execution_role
      )
      error_message = "Use separate execution roles for each enabled service. A shared execution role requires explicit acceptance and is limited to QA."
    }
    precondition {
      condition = local.ec2 ? try(
        can(regex("^ami-[a-f0-9]{17}$", local.settings.ec2.ami_id)) &&
        local.settings.ec2.min_size >= 0 &&
        local.settings.ec2.desired_size >= local.settings.ec2.min_size &&
        local.settings.ec2.max_size >= local.settings.ec2.desired_size &&
        local.settings.ec2.desired_size <= 10 &&
        alltrue([for cpu in values(local.settings.ec2.task_cpu) : cpu > 0 && floor(cpu) == cpu]) &&
        alltrue([for memory in values(local.settings.ec2.task_memory) : memory > 0 && floor(memory) == memory]), false
      ) : local.settings.ec2 == null
      error_message = "EC2 requires an approved x86-64 ECS AMI and coherent non-negative ASG capacity and task resource values."
    }
  }
}

module "network" {
  source = "../network"

  name              = local.name
  account_id        = var.account_id
  cidr              = var.cidr
  az_ids            = local.settings.az_ids
  request_peering   = local.settings.request_peering
  route_peering     = local.settings.route_peering
  bastion_ip        = local.settings.bastion_ip
  ad                = local.settings.ad
  shared_account_id = local.shared_account
  shared_vpc_id     = local.shared_vpc
  shared_cidr       = local.shared_cidr
  nat_enabled       = local.nat_active

  depends_on = [terraform_data.guardrails]
}

module "security" {
  source = "../security"

  name                      = local.name
  vpc_id                    = module.network.vpc_id
  vpc_cidr                  = var.cidr
  services                  = local.services
  ports                     = local.ports
  bastion_ip                = local.settings.bastion_ip
  ad                        = local.settings.ad
  internet_egress           = local.nat_active
  notification_mail_enabled = local.settings.notification_mail_enabled

  depends_on = [terraform_data.guardrails, module.network]
}

module "bastion" {
  count  = var.name == "prod" && var.bastion.enabled ? 1 : 0
  source = "../bastion"

  name                  = local.name
  enabled               = true
  vpc_id                = local.vpc_id
  vpc_cidr              = var.cidr
  az_id                 = var.bastion.az_id
  subnet_cidr           = var.bastion.subnet_cidr
  ami_id                = var.bastion.ami_id
  instance_type         = var.bastion.instance_type
  key_name              = var.bastion.key_name
  admin_cidrs           = var.bastion.admin_cidrs
  instance_profile_name = var.bastion.instance_profile_name
  internet_gateway_id   = module.network.internet_gateway_id

  depends_on = [module.network, module.security]
}

module "app_cluster" {
  source = "../app-cluster"

  name                     = local.name
  environment_name         = var.name
  region                   = local.region
  enabled                  = local.ec2
  active                   = local.runtime_active
  vpc_id                   = local.vpc_id
  subnet_ids               = [for subnet in local.app_subnets : subnet.id]
  security_group_ids       = local.app_security_group_ids
  task_execution_role_arns = local.settings.execution_role_arns
  task_role_arns           = local.settings.task_role_arns
  placement_constraints    = local.notification_auxiliary_enabled ? { notification = ["attribute:alergoassist.capacity == notification-auxiliary"] } : {}
  workloads                = local.runtime_workloads
  target_group_arns        = module.load_balancer.target_group_arns
  discovery_service_arns   = local.cloud_map ? { for service, discovery in aws_service_discovery_service.app : service => discovery.arn } : {}
  ami_id                   = try(local.settings.ec2.ami_id, null)
  instance_type            = try(local.settings.ec2.instance_type, "t3.medium")
  min_size                 = try(local.settings.ec2.min_size, 1)
  desired_size             = try(local.settings.ec2.desired_size, 1)
  max_size                 = try(local.settings.ec2.max_size, 1)
  task_cpu                 = try(local.settings.ec2.task_cpu, {})
  task_memory              = try(local.settings.ec2.task_memory, {})
  instance_profile_name    = try(local.settings.instance_profile_name, null)
  root_volume_encrypted    = try(local.settings.ec2.root_volume_encrypted, true)
  task_count               = local.scaling_min
  log_group_arns           = { for service, group in aws_cloudwatch_log_group.app : service => group.name }
  secret_arns              = { for service, secret in aws_secretsmanager_secret.application : service => secret.arn }
  ecr_repository_arns      = [for image in values(local.images) : "arn:aws:ecr:${local.region}:${local.runtime_account}:repository/${image.repository}"]

  depends_on = [terraform_data.guardrails, module.network, module.security]
}
