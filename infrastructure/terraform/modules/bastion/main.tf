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
  ipv4_cidrs = toset([for cidr in var.admin_cidrs : cidr if !strcontains(cidr, ":")])
  ipv6_cidrs = toset([for cidr in var.admin_cidrs : cidr if strcontains(cidr, ":")])
}

resource "terraform_data" "guardrails" {
  count = var.enabled ? 1 : 0

  lifecycle {
    precondition {
      condition     = var.ami_id != null && can(regex("^ami-[a-f0-9]{17}$", var.ami_id))
      error_message = "An enabled PROD Bastion requires an approved AMI ID."
    }
    precondition {
      condition     = var.key_name != null && trimspace(var.key_name) != ""
      error_message = "An enabled PROD Bastion requires its own SSH key name."
    }
    precondition {
      condition = length(var.admin_cidrs) > 0 && alltrue([
        for cidr in var.admin_cidrs : can(cidrhost(cidr, 0)) && lower(cidr) != "0.0.0.0/0" && lower(cidr) != "::/0"
      ])
      error_message = "Bastion SSH requires at least one valid administrative CIDR and forbids unrestricted IPv4 or IPv6 access."
    }
  }
}

resource "aws_internet_gateway" "this" {
  count  = var.enabled && var.internet_gateway_id == null ? 1 : 0
  vpc_id = var.vpc_id
  tags   = { Name = "${var.name}-bastion-igw", Environment = var.name, ManagedBy = "Terraform" }
}

resource "aws_subnet" "public" {
  count                   = var.enabled ? 1 : 0
  vpc_id                  = var.vpc_id
  availability_zone_id    = var.az_id
  cidr_block              = var.subnet_cidr
  map_public_ip_on_launch = false
  tags                    = { Name = "${var.name}-bastion-public", Environment = var.name, ManagedBy = "Terraform" }
  depends_on              = [terraform_data.guardrails]
}

resource "aws_route_table" "public" {
  count  = var.enabled ? 1 : 0
  vpc_id = var.vpc_id
  tags   = { Name = "${var.name}-bastion-public", Environment = var.name, ManagedBy = "Terraform" }
}

resource "aws_route" "default" {
  count                  = var.enabled ? 1 : 0
  route_table_id         = aws_route_table.public[0].id
  destination_cidr_block = "0.0.0.0/0"
  gateway_id             = var.internet_gateway_id != null ? var.internet_gateway_id : aws_internet_gateway.this[0].id
}

resource "aws_route_table_association" "public" {
  count          = var.enabled ? 1 : 0
  subnet_id      = aws_subnet.public[0].id
  route_table_id = aws_route_table.public[0].id
}

resource "aws_security_group" "this" {
  count       = var.enabled ? 1 : 0
  name        = "${var.name}-bastion"
  description = "Restricted administrative access to the PROD Bastion"
  vpc_id      = var.vpc_id
  tags        = { Name = "${var.name}-bastion", Environment = var.name, ManagedBy = "Terraform" }
}

resource "aws_vpc_security_group_ingress_rule" "ssh_ipv4" {
  for_each          = var.enabled ? local.ipv4_cidrs : toset([])
  security_group_id = aws_security_group.this[0].id
  cidr_ipv4         = each.value
  from_port         = 22
  to_port           = 22
  ip_protocol       = "tcp"
  description       = "SSH from an approved PROD administrator CIDR"
}

resource "aws_vpc_security_group_ingress_rule" "ssh_ipv6" {
  for_each          = var.enabled ? local.ipv6_cidrs : toset([])
  security_group_id = aws_security_group.this[0].id
  cidr_ipv6         = each.value
  from_port         = 22
  to_port           = 22
  ip_protocol       = "tcp"
  description       = "SSH from an approved PROD administrator CIDR"
}

resource "aws_vpc_security_group_egress_rule" "prod_vpc" {
  count             = var.enabled ? 1 : 0
  security_group_id = aws_security_group.this[0].id
  cidr_ipv4         = var.vpc_cidr
  ip_protocol       = "-1"
  description       = "Administrative traffic only to PROD private address space"
}

resource "aws_instance" "this" {
  count                       = var.enabled ? 1 : 0
  ami                         = var.ami_id
  instance_type               = var.instance_type
  subnet_id                   = aws_subnet.public[0].id
  key_name                    = var.key_name
  vpc_security_group_ids      = [aws_security_group.this[0].id]
  iam_instance_profile        = var.instance_profile_name
  associate_public_ip_address = false

  metadata_options {
    http_endpoint = "enabled"
    http_tokens   = "required"
  }

  root_block_device {
    encrypted             = true
    volume_type           = "gp3"
    delete_on_termination = true
  }

  tags       = { Name = "${var.name}-bastion", Environment = var.name, ManagedBy = "Terraform" }
  depends_on = [aws_route.default]
}

resource "aws_eip" "this" {
  count  = var.enabled ? 1 : 0
  domain = "vpc"
  tags   = { Name = "${var.name}-bastion", Environment = var.name, ManagedBy = "Terraform" }
}

resource "aws_eip_association" "this" {
  count         = var.enabled ? 1 : 0
  allocation_id = aws_eip.this[0].id
  instance_id   = aws_instance.this[0].id
}

output "instance_id" {
  value = try(aws_instance.this[0].id, null)
}

output "elastic_ip" {
  value = try(aws_eip.this[0].public_ip, null)
}

output "private_ip" {
  value = try(aws_instance.this[0].private_ip, null)
}

output "security_group_id" {
  value = try(aws_security_group.this[0].id, null)
}
