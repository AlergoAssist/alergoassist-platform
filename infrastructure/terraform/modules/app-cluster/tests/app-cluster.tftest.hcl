mock_provider "aws" {}

run "qa_active_one_host" {
  command = plan

  variables {
    name             = "alergoassist-qa"
    environment_name = "qa"
    region           = "us-east-1"
    enabled          = true
    active           = true
    vpc_id           = "vpc-qa"
    subnet_ids       = ["subnet-app-1", "subnet-app-2"]
    security_group_ids = {
      identity = "sg-identity"
    }
    task_execution_role_arns = { identity = "arn:aws:iam::111111111111:role/MockIdentityExecutionRole" }
    workloads = {
      identity = {
        image               = "111111111111.dkr.ecr.us-east-1.amazonaws.com/identity@sha256:${join("", [for _ in range(64) : "a"])}"
        port                = 8081
        edge_port           = 8081
        edge_container_name = "identity"
        envoy_enabled       = false
        envoy_image         = ""
        envoy_config        = ""
        env                 = {}
        secret_arn          = "arn:aws:secretsmanager:us-east-1:111111111111:secret:identity"
        secret_fields       = {}
        envoy_secret_fields = {}
        entrypoint          = ["/bin/sh", "-ec"]
        command             = ["exec java -jar /app/service.jar"]
        healthcheck         = "wget -q -O /dev/null http://127.0.0.1:9090/actuator/health"
        additional_ports    = []
      }
    }
    ami_id        = "ami-0123456789abcdef0"
    instance_type = "t3.medium"
    min_size      = 1
    desired_size  = 1
    max_size      = 1
    task_count    = 1
  }

  assert {
    condition     = aws_autoscaling_group.this[0].min_size == 1 && aws_autoscaling_group.this[0].desired_capacity == 1 && aws_ecs_capacity_provider.this[0].auto_scaling_group_provider[0].managed_scaling[0].status == "ENABLED"
    error_message = "QA active must provision one managed EC2 capacity unit."
  }

  assert {
    condition     = aws_launch_template.this[0].metadata_options[0].http_tokens == "required" && aws_launch_template.this[0].block_device_mappings[0].ebs[0].encrypted
    error_message = "The launch template must enforce IMDSv2 and encrypted EBS."
  }

  assert {
    condition     = strcontains(base64decode(aws_launch_template.this[0].user_data), "ECS_AWSVPC_BLOCK_IMDS=true") && alltrue([for task in aws_ecs_task_definition.app : task.execution_role_arn == "arn:aws:iam::111111111111:role/MockIdentityExecutionRole" && task.task_role_arn == null])
    error_message = "Tasks must use the approved execution role, no task role, and block host IMDS access."
  }

  assert {
    condition     = length(aws_ecs_service.app) == 1 && alltrue([for service in aws_ecs_service.app : service.desired_count == 1 && service.network_configuration[0].assign_public_ip == false]) && alltrue([for service in aws_ecs_task_definition.app : service.network_mode == "awsvpc" && contains(service.requires_compatibilities, "EC2")])
    error_message = "Each enabled microservice needs an independent awsvpc EC2 task and service."
  }
}

run "qa_inactive_zero_capacity" {
  command = plan

  variables {
    name                     = "alergoassist-qa"
    environment_name         = "qa"
    region                   = "us-east-1"
    enabled                  = true
    active                   = false
    vpc_id                   = "vpc-qa"
    subnet_ids               = ["subnet-app-1", "subnet-app-2"]
    security_group_ids       = { identity = "sg-identity", patient = "sg-patient" }
    task_execution_role_arns = { identity = "arn:aws:iam::111111111111:role/MockIdentityExecutionRole" }
    workloads = {
      identity = {
        image               = "111111111111.dkr.ecr.us-east-1.amazonaws.com/identity@sha256:${join("", [for _ in range(64) : "a"])}"
        port                = 8081
        edge_port           = 8081
        edge_container_name = "identity"
        envoy_enabled       = false
        envoy_image         = ""
        envoy_config        = ""
        env                 = {}
        secret_arn          = "arn:aws:secretsmanager:us-east-1:111111111111:secret:identity"
        secret_fields       = {}
        envoy_secret_fields = {}
        entrypoint          = ["/bin/sh", "-ec"]
        command             = ["exec java -jar /app/service.jar"]
        healthcheck         = "wget -q -O /dev/null http://127.0.0.1:9090/actuator/health"
        additional_ports    = []
      }
    }
    ami_id       = "ami-0123456789abcdef0"
    min_size     = 1
    desired_size = 1
    max_size     = 1
    task_count   = 1
  }

  assert {
    condition     = aws_autoscaling_group.this[0].min_size == 0 && aws_autoscaling_group.this[0].desired_capacity == 0 && aws_autoscaling_group.this[0].max_size == 0 && aws_ecs_capacity_provider.this[0].auto_scaling_group_provider[0].managed_scaling[0].status == "ENABLED"
    error_message = "Inactive QA must stop EC2 capacity while keeping managed scaling stable."
  }

  assert {
    condition     = alltrue([for service in aws_ecs_service.app : service.desired_count == 0]) && length(aws_ecs_task_definition.app) == 1
    error_message = "Inactive QA must retain service definitions while reducing desired tasks to zero."
  }
}

run "reuses_existing_instance_profile" {
  command = plan

  override_data {
    target = data.aws_iam_instance_profile.existing
    values = {
      name = "LabInstanceProfile"
    }
  }

  variables {
    name             = "alergoassist-qa"
    environment_name = "qa"
    region           = "us-east-1"
    enabled          = true
    active           = true
    vpc_id           = "vpc-qa"
    subnet_ids       = ["subnet-app-1", "subnet-app-2"]
    security_group_ids = {
      identity = "sg-identity"
    }
    task_execution_role_arns = {
      identity = "arn:aws:iam::072800617177:role/LabRole"
    }
    workloads = {
      identity = {
        image               = "111111111111.dkr.ecr.us-east-1.amazonaws.com/identity@sha256:${join("", [for _ in range(64) : "a"])}"
        port                = 8081
        edge_port           = 8081
        edge_container_name = "identity"
        envoy_enabled       = false
        envoy_image         = ""
        envoy_config        = ""
        env                 = {}
        secret_arn          = "arn:aws:secretsmanager:us-east-1:072800617177:secret:identity"
        secret_fields       = {}
        envoy_secret_fields = {}
        entrypoint          = ["/bin/sh", "-ec"]
        command             = ["exec java -jar /app/service.jar"]
        healthcheck         = "wget -q -O /dev/null http://127.0.0.1:9090/actuator/health"
        additional_ports    = []
      }
    }
    ami_id                = "ami-0123456789abcdef0"
    instance_type         = "t3.medium"
    min_size              = 1
    desired_size          = 1
    max_size              = 1
    task_count            = 1
    instance_profile_name = "LabInstanceProfile"
  }

  assert {
    condition     = length(aws_iam_role.instance) == 0 && length(aws_iam_role_policy.instance) == 0 && length(aws_iam_instance_profile.this) == 0
    error_message = "An existing Academy instance profile must prevent Terraform from creating IAM role or profile resources."
  }

  assert {
    condition     = aws_launch_template.this[0].iam_instance_profile[0].name == "LabInstanceProfile"
    error_message = "The launch template must attach the explicitly supplied existing instance profile."
  }
}

run "prod_capacity_profile" {
  command = plan

  variables {
    name                     = "alergoassist-prod"
    environment_name         = "prod"
    region                   = "us-east-1"
    enabled                  = true
    active                   = true
    vpc_id                   = "vpc-prod"
    subnet_ids               = ["subnet-app-1", "subnet-app-2", "subnet-app-3"]
    security_group_ids       = { identity = "sg-identity", patient = "sg-patient" }
    task_execution_role_arns = { identity = "arn:aws:iam::111111111111:role/MockIdentityExecutionRole" }
    workloads = {
      identity = {
        image               = "111111111111.dkr.ecr.us-east-1.amazonaws.com/identity@sha256:${join("", [for _ in range(64) : "a"])}"
        port                = 8081
        edge_port           = 8081
        edge_container_name = "identity"
        envoy_enabled       = false
        envoy_image         = ""
        envoy_config        = ""
        env                 = {}
        secret_arn          = "arn:aws:secretsmanager:us-east-1:111111111111:secret:identity"
        secret_fields       = {}
        envoy_secret_fields = {}
        entrypoint          = ["/bin/sh", "-ec"]
        command             = ["exec java -jar /app/service.jar"]
        healthcheck         = "wget -q -O /dev/null http://127.0.0.1:9090/actuator/health"
        additional_ports    = []
      }
    }
    ami_id       = "ami-0123456789abcdef0"
    min_size     = 2
    desired_size = 2
    max_size     = 3
    task_count   = 2
  }

  assert {
    condition     = aws_autoscaling_group.this[0].min_size == 2 && aws_autoscaling_group.this[0].desired_capacity == 2 && aws_autoscaling_group.this[0].max_size == 3 && alltrue([for service in aws_ecs_service.app : service.desired_count == 2])
    error_message = "PROD must use its independent higher capacity profile."
  }
}

run "reject_invalid_capacity" {
  command = plan

  variables {
    name                     = "alergoassist-qa"
    environment_name         = "qa"
    region                   = "us-east-1"
    enabled                  = true
    active                   = true
    vpc_id                   = "vpc-qa"
    subnet_ids               = ["subnet-app-1", "subnet-app-2"]
    security_group_ids       = { identity = "sg-identity", patient = "sg-patient" }
    task_execution_role_arns = { identity = "arn:aws:iam::111111111111:role/MockIdentityExecutionRole" }
    workloads = {
      identity = {
        image               = "111111111111.dkr.ecr.us-east-1.amazonaws.com/identity@sha256:${join("", [for _ in range(64) : "a"])}"
        port                = 8081
        edge_port           = 8081
        edge_container_name = "identity"
        envoy_enabled       = false
        envoy_image         = ""
        envoy_config        = ""
        env                 = {}
        secret_arn          = "arn:aws:secretsmanager:us-east-1:111111111111:secret:identity"
        secret_fields       = {}
        envoy_secret_fields = {}
        entrypoint          = ["/bin/sh", "-ec"]
        command             = ["exec java -jar /app/service.jar"]
        healthcheck         = "wget -q -O /dev/null http://127.0.0.1:9090/actuator/health"
        additional_ports    = []
      }
    }
    ami_id       = "ami-0123456789abcdef0"
    min_size     = 2
    desired_size = 1
    max_size     = 1
  }

  expect_failures = [terraform_data.guardrails]
}
