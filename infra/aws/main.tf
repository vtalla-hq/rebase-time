locals {
  secrets          = toset(["db-password", "jwt-secret"])
  log_group        = "/rebase/containers"
  metric_namespace = "Rebase"
  account          = data.aws_caller_identity.current.account_id
  arn_prefix = {
    for service in ["ssm", "logs"] : service => "arn:aws:${service}:${var.region}:${local.account}"
  }
}

data "aws_ssm_parameter" "al2023" {
  name = "/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-arm64"
}

resource "aws_instance" "host" {
  ami                         = data.aws_ssm_parameter.al2023.insecure_value
  instance_type               = var.instance_type
  subnet_id                   = aws_subnet.public.id
  vpc_security_group_ids      = [aws_security_group.host.id]
  associate_public_ip_address = true # the way out, in place of a NAT gateway
  iam_instance_profile        = aws_iam_instance_profile.host.name

  user_data = templatefile("${path.module}/user-data.sh.tftpl", {
    region           = var.region
    log_group        = local.log_group
    metric_namespace = local.metric_namespace
  })

  credit_specification {
    cpu_credits = "standard" # slow down when credits run out; the T4g default bills for more
  }

  metadata_options {
    http_tokens                 = "required"
    http_put_response_hop_limit = 1 # containers cannot reach the host's credentials
  }

  root_block_device {
    volume_type = "gp3"
    volume_size = 30
    encrypted   = true
  }

  tags = { Name = "rebase" }

  lifecycle {
    # A new Amazon Linux image must not replace the host and its database volume.
    ignore_changes = [ami]
  }

  # First boot starts logging and calls SSM at once.
  depends_on = [
    aws_cloudwatch_log_group.containers,
    aws_iam_role_policy.host,
    aws_route_table_association.public,
  ]
}

resource "aws_ssm_document" "deploy" {
  name          = "rebase-deploy"
  document_type = "Command"
  content = jsonencode({
    schemaVersion = "2.2"
    description   = "Build and start one commit of Rebase with Docker Compose"
    parameters = {
      GitSha = {
        type           = "String"
        description    = "Full commit hash on main"
        allowedPattern = "^[0-9a-f]{40}$"
      }
    }
    mainSteps = [{
      action = "aws:runShellScript"
      name   = "deploy"
      inputs = {
        timeoutSeconds = "3000"
        runCommand = split("\n", templatefile("${path.module}/deploy.sh.tftpl", {
          region         = var.region
          repository_url = var.repository_url
        }))
      }
    }]
  })
}
