terraform {
  required_version = ">= 1.10, < 2.0"

  backend "s3" {
    region              = "us-east-1"
    allowed_account_ids = ["763348635102"]
    encrypt             = true
    use_lockfile        = true
  }

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }
}

provider "aws" {
  region              = "us-east-1"
  allowed_account_ids = ["763348635102"]

  default_tags {
    tags = {
      Project     = "AlergoAssist"
      Environment = "shared"
      ManagedBy   = "Terraform"
    }
  }
}

locals {
  vpc_id = "vpc-08123a133190500c0"
  peers = {
    qa   = { cidr = "10.10.0.0/16", account = "072800617177" }
    prod = { cidr = "10.20.0.0/16", account = "767398101419" }
  }
  routes = {
    for route in flatten([
      for env, peer in var.peerings : [
        for key, id in peer.route_tables : { env = env, key = key, table_id = id }
      ]
    ]) : "${route.env}/${route.key}" => route
  }
  ad_cidrs = {
    for subnet in flatten([
      for env, peer in var.peerings : [
        for index in [10, 11] : {
          key  = "${env}/${index}"
          cidr = cidrsubnet(local.peers[env].cidr, 8, index)
        } if peer.allow_ldaps
      ]
    ]) : subnet.key => subnet.cidr
  }
}

data "aws_vpc_peering_connection" "request" {
  for_each      = var.peerings
  id            = each.value.id
  owner_id      = local.peers[each.key].account
  cidr_block    = local.peers[each.key].cidr
  peer_owner_id = "763348635102"
  peer_vpc_id   = local.vpc_id

  filter {
    name   = "status-code"
    values = ["pending-acceptance", "active"]
  }
}

resource "aws_vpc_peering_connection_accepter" "environment" {
  for_each                  = var.peerings
  vpc_peering_connection_id = data.aws_vpc_peering_connection.request[each.key].id
  auto_accept               = true
  tags                      = { Name = "alergoassist-${each.key}-shared" }
}

data "aws_route_table" "shared" {
  for_each       = local.routes
  route_table_id = each.value.table_id
  vpc_id         = local.vpc_id
}

resource "aws_route" "to_environment" {
  for_each                  = local.routes
  route_table_id            = data.aws_route_table.shared[each.key].id
  destination_cidr_block    = local.peers[each.value.env].cidr
  vpc_peering_connection_id = aws_vpc_peering_connection_accepter.environment[each.value.env].id
}

resource "aws_route53_zone_association" "qa_discovery" {
  count      = var.qa_discovery_zone_id == null ? 0 : 1
  zone_id    = var.qa_discovery_zone_id
  vpc_id     = local.vpc_id
  vpc_region = "us-east-1"
}

data "aws_security_group" "ad" {
  count  = length(local.ad_cidrs) > 0 && var.ad_security_group_id != null ? 1 : 0
  id     = var.ad_security_group_id
  vpc_id = local.vpc_id
}

resource "aws_vpc_security_group_ingress_rule" "ldaps" {
  for_each          = local.ad_cidrs
  security_group_id = try(data.aws_security_group.ad[0].id, null)
  description       = "LDAPS from AlergoAssist ${each.key}"
  cidr_ipv4         = each.value
  ip_protocol       = "tcp"
  from_port         = 636
  to_port           = 636

  lifecycle {
    precondition {
      condition     = var.ad_security_group_id != null
      error_message = "LDAPS requires the existing AD security group ID from the Shared VPC."
    }
  }

  depends_on = [aws_route.to_environment]
}

data "aws_iam_policy_document" "ecr_pull" {
  for_each = var.ecr_pull_roles

  statement {
    sid    = "AlergoAssistEnvironmentPull"
    effect = "Allow"
    actions = [
      "ecr:BatchCheckLayerAvailability",
      "ecr:BatchGetImage",
      "ecr:GetDownloadUrlForLayer"
    ]

    principals {
      type        = "AWS"
      identifiers = each.value
    }
  }
}

output "ecr_repository_policy_fragments" {
  description = "Repository-specific grants for the existing policy owner to merge. This root does not own ECR policies."
  value       = { for repo, policy in data.aws_iam_policy_document.ecr_pull : repo => policy.json }
}

output "peering_ids" {
  value = { for env, peer in aws_vpc_peering_connection_accepter.environment : env => peer.id }
}
