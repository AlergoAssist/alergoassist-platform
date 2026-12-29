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
  name        = var.name
  shared_cidr = var.shared_cidr
  subnets = {
    for index, az in var.az_ids : tostring(index) => {
      az   = az
      app  = cidrsubnet(var.cidr, 8, index + 10)
      data = cidrsubnet(var.cidr, 8, index + 20)
    }
  }
}

resource "terraform_data" "guardrails" {
  input = {
    name = var.name
    cidr = var.cidr
  }

  lifecycle {
    precondition {
      condition     = length(var.az_ids) >= 2 && length(var.az_ids) <= 3 && length(distinct(var.az_ids)) == length(var.az_ids) && alltrue([for az in var.az_ids : can(regex("^use1-az[0-9]+$", az))])
      error_message = "Network requires two or three distinct us-east-1 Availability Zone IDs."
    }

    precondition {
      condition = (
        cidrnetmask(var.cidr) == "255.255.0.0" &&
        cidrnetmask(var.shared_cidr) == "255.255.0.0" &&
        join(".", slice(split(".", cidrhost(var.cidr, 0)), 0, 2)) !=
        join(".", slice(split(".", cidrhost(var.shared_cidr, 0)), 0, 2))
      )
      error_message = "Environment and Shared CIDRs must be distinct /16 networks."
    }
  }
}

resource "aws_vpc" "this" {
  cidr_block           = var.cidr
  enable_dns_support   = true
  enable_dns_hostnames = true
  tags                 = { Name = var.name }

  depends_on = [terraform_data.guardrails]
}

resource "aws_subnet" "app" {
  for_each                = local.subnets
  vpc_id                  = aws_vpc.this.id
  availability_zone_id    = each.value.az
  cidr_block              = each.value.app
  map_public_ip_on_launch = false
  tags                    = { Name = "${var.name}-app-${each.key}" }
}

resource "aws_subnet" "data" {
  for_each                = local.subnets
  vpc_id                  = aws_vpc.this.id
  availability_zone_id    = each.value.az
  cidr_block              = each.value.data
  map_public_ip_on_launch = false
  tags                    = { Name = "${var.name}-data-${each.key}" }
}

resource "aws_route_table" "app" {
  vpc_id = aws_vpc.this.id
  tags   = { Name = "${var.name}-app" }
}

resource "aws_route_table" "data" {
  vpc_id = aws_vpc.this.id
  tags   = { Name = "${var.name}-data" }
}

resource "aws_internet_gateway" "nat" {
  count  = var.nat_enabled ? 1 : 0
  vpc_id = aws_vpc.this.id
  tags   = { Name = "${var.name}-nat-egress" }
}

resource "aws_subnet" "public_nat" {
  count                   = var.nat_enabled ? 1 : 0
  vpc_id                  = aws_vpc.this.id
  availability_zone_id    = var.az_ids[0]
  cidr_block              = cidrsubnet(var.cidr, 8, 1)
  map_public_ip_on_launch = true
  tags                    = { Name = "${var.name}-nat-public" }
}

resource "aws_route_table" "public_nat" {
  count  = var.nat_enabled ? 1 : 0
  vpc_id = aws_vpc.this.id
  tags   = { Name = "${var.name}-nat-public" }
}

resource "aws_route" "public_nat_default" {
  count                  = var.nat_enabled ? 1 : 0
  route_table_id         = aws_route_table.public_nat[0].id
  destination_cidr_block = "0.0.0.0/0"
  gateway_id             = aws_internet_gateway.nat[0].id
}

resource "aws_route_table_association" "public_nat" {
  count          = var.nat_enabled ? 1 : 0
  subnet_id      = aws_subnet.public_nat[0].id
  route_table_id = aws_route_table.public_nat[0].id
}

resource "aws_eip" "nat" {
  count  = var.nat_enabled ? 1 : 0
  domain = "vpc"
  tags   = { Name = "${var.name}-nat" }
}

resource "aws_nat_gateway" "this" {
  count         = var.nat_enabled ? 1 : 0
  allocation_id = aws_eip.nat[0].id
  subnet_id     = aws_subnet.public_nat[0].id
  tags          = { Name = "${var.name}-nat" }
  depends_on    = [aws_internet_gateway.nat]
}

resource "aws_route" "nat" {
  count                  = var.nat_enabled ? 1 : 0
  route_table_id         = aws_route_table.app.id
  destination_cidr_block = "0.0.0.0/0"
  nat_gateway_id         = aws_nat_gateway.this[0].id
}

resource "aws_route_table_association" "app" {
  for_each       = aws_subnet.app
  subnet_id      = each.value.id
  route_table_id = aws_route_table.app.id
}

resource "aws_route_table_association" "data" {
  for_each       = aws_subnet.data
  subnet_id      = each.value.id
  route_table_id = aws_route_table.data.id
}

resource "aws_default_security_group" "closed" {
  vpc_id = aws_vpc.this.id
}

resource "aws_vpc_peering_connection" "shared" {
  count         = var.request_peering ? 1 : 0
  vpc_id        = aws_vpc.this.id
  peer_vpc_id   = var.shared_vpc_id
  peer_owner_id = var.shared_account_id
  auto_accept   = false
  tags          = { Name = "${var.name}-shared" }
}

data "aws_vpc_peering_connection" "active" {
  count         = var.route_peering ? 1 : 0
  id            = aws_vpc_peering_connection.shared[0].id
  owner_id      = var.account_id
  peer_owner_id = var.shared_account_id
  peer_vpc_id   = var.shared_vpc_id
  status        = "active"
}

resource "aws_route" "ad" {
  count                     = var.route_peering && var.ad != null ? 1 : 0
  route_table_id            = aws_route_table.app.id
  destination_cidr_block    = "${var.ad.ip}/32"
  vpc_peering_connection_id = data.aws_vpc_peering_connection.active[0].id
}

resource "aws_route" "bastion" {
  count                     = var.route_peering && var.bastion_ip != null ? 1 : 0
  route_table_id            = aws_route_table.data.id
  destination_cidr_block    = "${var.bastion_ip}/32"
  vpc_peering_connection_id = data.aws_vpc_peering_connection.active[0].id
}

resource "aws_route" "app_bastion" {
  count                     = var.route_peering && var.bastion_ip != null && var.bastion_ip != try(var.ad.ip, null) ? 1 : 0
  route_table_id            = aws_route_table.app.id
  destination_cidr_block    = "${var.bastion_ip}/32"
  vpc_peering_connection_id = data.aws_vpc_peering_connection.active[0].id
}

resource "aws_route53_zone" "ad" {
  count = var.ad == null ? 0 : 1
  name  = var.ad.hostname

  vpc {
    vpc_id = aws_vpc.this.id
  }
}

resource "aws_route53_record" "ad" {
  count   = var.ad == null ? 0 : 1
  zone_id = aws_route53_zone.ad[0].zone_id
  name    = var.ad.hostname
  type    = "A"
  ttl     = 60
  records = [var.ad.ip]
}

output "vpc_id" {
  value = aws_vpc.this.id
}

output "vpc_cidr" {
  value = var.cidr
}

output "app_subnet_ids" {
  value = { for key, subnet in aws_subnet.app : key => subnet.id }
}

output "data_subnet_ids" {
  value = { for key, subnet in aws_subnet.data : key => subnet.id }
}

output "app_subnet_cidrs" {
  value = { for key, subnet in aws_subnet.app : key => subnet.cidr_block }
}

output "data_subnet_cidrs" {
  value = { for key, subnet in aws_subnet.data : key => subnet.cidr_block }
}

output "app_route_table_id" {
  value = aws_route_table.app.id
}

output "data_route_table_id" {
  value = aws_route_table.data.id
}

output "peering_id" {
  value = try(aws_vpc_peering_connection.shared[0].id, null)
}

output "nat_gateway_id" {
  value = try(aws_nat_gateway.this[0].id, null)
}

output "nat_enabled" {
  value = var.nat_enabled
}

output "internet_gateway_id" {
  value = try(aws_internet_gateway.nat[0].id, null)
}
