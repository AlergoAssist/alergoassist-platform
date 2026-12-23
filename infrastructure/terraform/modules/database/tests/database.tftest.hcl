mock_provider "aws" {
  mock_resource "aws_db_instance" {
    defaults = {
      address = "private-rds.example.invalid"
      master_user_secret = [{
        secret_arn    = "arn:aws:secretsmanager:us-east-1:111111111111:secret:mock-rds-admin"
        secret_status = "active"
      }]
    }
  }
}

run "qa_uses_one_physical_instance_with_logical_contracts" {
  command = plan

  variables {
    name                    = "qa"
    is_prod                 = false
    vpc_id                  = "vpc-00000000000000001"
    subnet_ids              = ["subnet-00000000000000001", "subnet-00000000000000002"]
    app_groups              = { identity = "sg-identity", patient = "sg-patient" }
    bastion_ip              = null
    physical                = false
    instance_class          = "db.t4g.micro"
    multi_az                = false
    allocated_storage       = 20
    backup_retention_period = 7
    log_kms_key_arn         = null
  }

  assert {
    condition = (
      length(aws_db_instance.postgres) == 1 &&
      aws_db_instance.postgres["shared"].allocated_storage == 20 &&
      aws_db_instance.postgres["shared"].backup_retention_period == 7 &&
      length(output.logical_database_contract) == 2 &&
      output.logical_database_contract.identity.instance == "shared" &&
      output.logical_database_contract.identity.database == "identity_db" &&
      output.logical_database_contract.patient.role == "patient_app"
    )
    error_message = "QA must use one RDS instance and independent logical database contracts."
  }
}

run "prod_can_use_physical_isolation_and_independent_capacity" {
  command = plan

  variables {
    name                    = "prod"
    is_prod                 = true
    vpc_id                  = "vpc-00000000000000002"
    subnet_ids              = ["subnet-00000000000000003", "subnet-00000000000000004"]
    app_groups              = { identity = "sg-identity", patient = "sg-patient" }
    bastion_ip              = null
    physical                = true
    instance_class          = "db.t4g.small"
    multi_az                = true
    allocated_storage       = 40
    backup_retention_period = 30
    log_kms_key_arn         = null
  }

  assert {
    condition = (
      length(aws_db_instance.postgres) == 2 &&
      alltrue([for instance in aws_db_instance.postgres : instance.allocated_storage == 40 && instance.backup_retention_period == 30]) &&
      output.logical_database_contract.identity.instance == "identity" &&
      output.logical_database_contract.patient.instance == "patient"
    )
    error_message = "PROD must keep physical isolation and independently configurable RDS capacity."
  }
}
