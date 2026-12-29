# Non-executable proposal. Replace every placeholder only after the PROD design and AWS limits are approved.
authorized_account_id = "<PROD_AWS_ACCOUNT_ID>"

deployment = {
  # Proposal: three AZs, private endpoints, and EC2 runtime without NAT Gateway.
  az_ids                    = ["use1-az1", "use1-az2", "use1-az4"]
  runtime                   = "ec2"
  start_ec2                 = true
  databases                 = true
  database_multi_az         = true
  database_backup_retention = 30

  appointment_enabled = true
  qa_mode             = "active"
  private_endpoints   = true
  endpoint_az_count   = 2

  # Two task replicas are the PROD baseline; the upper value is only a future Fargate ceiling.
  fargate_scaling = {
    min_capacity  = 2
    max_capacity  = 4
    cpu_target    = 60
    memory_target = 70
  }

  load_balancer = {
    certificate_arn = "<PROD_ACM_CERTIFICATE_ARN>"
    tls_server_name = "<PROD_INTERNAL_TLS_NAME>"
  }

  http_api = {
    throttling_rate_limit  = 200
    throttling_burst_limit = 400
  }
  cors_allowed_origins = ["https://<PROD_FRONTEND_ORIGIN>"]
  dns_suffix           = "<PROD_PRIVATE_DNS_SUFFIX>"

  images = {
    identity    = { repository = "<IDENTITY_ECR_REPOSITORY>", digest = "sha256:<64_HEX_DIGEST>" }
    patient     = { repository = "<PATIENT_ECR_REPOSITORY>", digest = "sha256:<64_HEX_DIGEST>" }
    appointment = { repository = "<APPOINTMENT_ECR_REPOSITORY>", digest = "sha256:<64_HEX_DIGEST>" }
  }

  execution_role_arns = {
    identity    = "<IDENTITY_EXECUTION_ROLE_ARN>"
    patient     = "<PATIENT_EXECUTION_ROLE_ARN>"
    appointment = "<APPOINTMENT_EXECUTION_ROLE_ARN>"
  }

  ec2 = {
    ami_id        = "<PROD_AMI_ID>"
    instance_type = "t3.large"
    min_size      = 2
    desired_size  = 3
    max_size      = 4
  }
}
