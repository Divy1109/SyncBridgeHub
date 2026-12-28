# The Compose host (ADR-0013): t4g.small, Amazon Linux 2023 arm64, Elastic IP, IMDSv2 only, no SSH key (SSM Session
# Manager), encrypted gp3 root volume. User data installs Docker and the Compose plugin only; the deploy workflow
# copies the Compose files and starts the stack (docs/19 §6).

data "aws_ssm_parameter" "al2023_arm64" {
  name = "/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-arm64"
}

resource "aws_instance" "host" {
  ami                         = data.aws_ssm_parameter.al2023_arm64.value
  instance_type               = var.instance_type
  subnet_id                   = var.subnet_id
  vpc_security_group_ids      = [var.security_group_id]
  iam_instance_profile        = var.instance_profile_name
  associate_public_ip_address = false
  user_data_replace_on_change = true
  user_data = templatefile("${path.module}/user-data.sh.tftpl", {
    compose_version = var.compose_version
  })

  # Hop limit 1 (docs/14 §4): only host-networked containers (hub, mock-erp, migrate) reach the instance role;
  # Caddy, on the Docker bridge, cannot.
  metadata_options {
    http_endpoint               = "enabled"
    http_tokens                 = "required"
    http_put_response_hop_limit = 1
    instance_metadata_tags      = "disabled"
  }

  root_block_device {
    volume_type = "gp3"
    volume_size = 20
    encrypted   = true
  }

  tags = { Name = var.name }

  # FC-42: once the Elastic IP is attached, AWS reports a public IP on the instance, so the provider reads
  # associate_public_ip_address as true; without ignoring it every apply replaces the host (17 Dec 2026).
  lifecycle {
    ignore_changes = [ami, associate_public_ip_address]
  }
}

resource "aws_eip" "host" {
  domain   = "vpc"
  instance = aws_instance.host.id
  tags     = { Name = var.name }
}
