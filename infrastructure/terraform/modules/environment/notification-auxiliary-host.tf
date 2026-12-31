data "aws_iam_instance_profile" "notification_auxiliary" {
  count = local.notification_auxiliary_host_enabled ? 1 : 0
  name  = local.settings.notification_auxiliary_host.instance_profile_name
}

data "aws_subnet" "notification_auxiliary" {
  count = local.notification_auxiliary_host_enabled ? 1 : 0
  id    = local.app_subnets["0"].id
}

locals {
  notification_auxiliary_ingress = {
    kafka_from_appointment   = { source = "appointment", port = 9092 }
    rabbit_from_appointment  = { source = "appointment", port = 5672 }
    kafka_from_notification  = { source = "notification", port = 9092 }
    rabbit_from_notification = { source = "notification", port = 5672 }
    n8n_from_patient         = { source = "patient", port = 5678 }
  }
}

resource "aws_security_group" "notification_auxiliary" {
  count       = local.notification_auxiliary_host_enabled ? 1 : 0
  name        = "${local.name}-notification-auxiliary"
  description = "Private host for opt-in Notification dependencies"
  vpc_id      = local.vpc_id

  tags = {
    Name    = "${local.name}-notification-auxiliary"
    Service = "notification"
  }
}

resource "aws_vpc_security_group_egress_rule" "notification_auxiliary_https" {
  count             = local.notification_auxiliary_host_enabled ? 1 : 0
  security_group_id = aws_security_group.notification_auxiliary[0].id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
  description       = "AWS APIs and private endpoints"
}

resource "aws_vpc_security_group_egress_rule" "notification_auxiliary_dns" {
  count             = local.notification_auxiliary_host_enabled ? 1 : 0
  security_group_id = aws_security_group.notification_auxiliary[0].id
  cidr_ipv4         = "${cidrhost(var.cidr, 2)}/32"
  ip_protocol       = "udp"
  from_port         = 53
  to_port           = 53
  description       = "VPC DNS resolution"
}

resource "aws_vpc_security_group_ingress_rule" "notification_auxiliary_internal" {
  for_each = {
    for key, rule in local.notification_auxiliary_ingress : key => rule
    if local.notification_auxiliary_host_enabled && contains(keys(local.app_security_group_ids), rule.source)
  }

  security_group_id            = aws_security_group.notification_auxiliary[0].id
  referenced_security_group_id = local.app_security_group_ids[each.value.source]
  ip_protocol                  = "tcp"
  from_port                    = each.value.port
  to_port                      = each.value.port
  description                  = "Private ${each.value.source} access to Notification dependency"
}

resource "aws_vpc_security_group_egress_rule" "app_to_notification_auxiliary" {
  for_each = {
    for key, rule in {
      appointment_kafka   = { source = "appointment", port = 9092 }
      appointment_rabbit  = { source = "appointment", port = 5672 }
      notification_kafka  = { source = "notification", port = 9092 }
      notification_rabbit = { source = "notification", port = 5672 }
      patient_n8n         = { source = "patient", port = 5678 }
    } : key => rule
    if local.notification_auxiliary_host_enabled && contains(keys(local.app_security_group_ids), rule.source)
  }

  security_group_id            = local.app_security_group_ids[each.value.source]
  referenced_security_group_id = aws_security_group.notification_auxiliary[0].id
  ip_protocol                  = "tcp"
  from_port                    = each.value.port
  to_port                      = each.value.port
  description                  = "${each.value.source} access to the private Notification auxiliary host"
}

resource "aws_ebs_volume" "notification_auxiliary" {
  count             = local.notification_auxiliary_host_enabled ? 1 : 0
  availability_zone = data.aws_subnet.notification_auxiliary[0].availability_zone
  size              = local.settings.notification_auxiliary_host.ebs_size_gib
  type              = "gp3"
  encrypted         = true

  lifecycle {
    prevent_destroy = true
  }

  tags = {
    Name    = "${local.name}-notification-auxiliary-data"
    Service = "notification"
  }
}

resource "aws_instance" "notification_auxiliary" {
  count                       = local.notification_auxiliary_host_enabled ? 1 : 0
  ami                         = local.settings.notification_auxiliary_host.ami_id
  instance_type               = local.settings.notification_auxiliary_host.instance_type
  subnet_id                   = local.app_subnets["0"].id
  vpc_security_group_ids      = [aws_security_group.notification_auxiliary[0].id]
  iam_instance_profile        = data.aws_iam_instance_profile.notification_auxiliary[0].name
  associate_public_ip_address = false

  user_data = join("\n", [
    "#!/bin/bash",
    "set -euo pipefail",
    "systemctl stop ecs || true",
    "cat >/etc/ecs/ecs.config <<'EOF'",
    "ECS_CLUSTER=${local.name}",
    "ECS_ENABLE_TASK_IAM_ROLE=true",
    "ECS_ENABLE_TASK_IAM_ROLE_NETWORK_HOST=true",
    "ECS_AWSVPC_BLOCK_IMDS=true",
    "ECS_RESERVED_MEMORY=2048",
    "ECS_INSTANCE_ATTRIBUTES={\"alergoassist.capacity\":\"notification-auxiliary\"}",
    "EOF",
    "volume_id=\"${aws_ebs_volume.notification_auxiliary[0].id}\"",
    "device=\"\"",
    "for attempt in $(seq 1 30); do for candidate in /dev/nvme*n1; do [ -b \"$candidate\" ] || continue; actual=$(ebsnvme-id -u \"$candidate\" 2>/dev/null || true); if [ \"$actual\" = \"$volume_id\" ]; then device=\"$candidate\"; break 2; fi; done; sleep 2; done",
    "if [ -z \"$device\" ]; then echo \"Expected EBS volume $volume_id is not attached; refusing to start.\" >&2; exit 1; fi",
    "root_source=$(findmnt -n -o SOURCE /)",
    "root_parent=$(lsblk -no PKNAME \"$root_source\" 2>/dev/null || true)",
    "device_name=$(basename \"$device\")",
    "if [ \"$device\" = \"$root_source\" ] || [ \"$device_name\" = \"$root_parent\" ]; then echo 'Resolved EBS device is the root device; refusing to mount it.' >&2; exit 1; fi",
    "filesystem=$(blkid -s TYPE -o value \"$device\" 2>/dev/null || true)",
    "if [ \"$filesystem\" != 'ext4' ]; then echo 'Expected an already formatted ext4 EBS volume; refusing to format it automatically.' >&2; exit 1; fi",
    "volume_uuid=$(blkid -s UUID -o value \"$device\")",
    "install -d -m 0750 /srv/alergoassist",
    "grep -q \"^UUID=$volume_uuid /srv/alergoassist ext4 \" /etc/fstab || echo \"UUID=$volume_uuid /srv/alergoassist ext4 defaults,nofail 0 2\" >> /etc/fstab",
    "mountpoint -q /srv/alergoassist || mount /srv/alergoassist",
    "findmnt -rn -M /srv/alergoassist >/dev/null || { echo 'EBS mount verification failed; refusing to start ECS.' >&2; exit 1; }",
    "install -d -m 0750 /srv/alergoassist/kafka /srv/alergoassist/rabbitmq /srv/alergoassist/n8n",
    "systemctl enable ecs",
    "systemctl start ecs",
  ])

  metadata_options {
    http_endpoint               = "enabled"
    http_tokens                 = "required"
    http_put_response_hop_limit = 1
  }

  root_block_device {
    encrypted   = true
    volume_type = "gp3"
    volume_size = 30
  }

  tags = {
    Name    = "${local.name}-notification-auxiliary"
    Service = "notification"
  }
}

resource "aws_volume_attachment" "notification_auxiliary" {
  count       = local.notification_auxiliary_host_enabled ? 1 : 0
  device_name = "/dev/sdf"
  volume_id   = aws_ebs_volume.notification_auxiliary[0].id
  instance_id = aws_instance.notification_auxiliary[0].id
}

resource "aws_route53_record" "notification_auxiliary" {
  count   = local.notification_auxiliary_host_enabled ? 1 : 0
  zone_id = local.settings.notification_auxiliary_host.private_dns_zone_id
  name    = local.settings.notification_auxiliary_host.private_dns_name
  type    = "A"
  ttl     = 30
  records = [aws_instance.notification_auxiliary[0].private_ip]
}
