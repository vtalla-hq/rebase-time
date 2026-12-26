data "aws_caller_identity" "current" {}

# --- The instance ---

resource "aws_iam_role" "host" {
  name = "rebase-host"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Action    = "sts:AssumeRole"
      Principal = { Service = "ec2.amazonaws.com" }
    }]
  })
}

resource "aws_iam_instance_profile" "host" {
  name = "rebase-host"
  role = aws_iam_role.host.name
}

resource "aws_iam_role_policy" "host" {
  name = "rebase-host"
  role = aws_iam_role.host.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        # AWS's AmazonSSMManagedInstanceCore would also let the host read every parameter in the
        # account. These calls accept no resource narrower than "*".
        Sid    = "SsmAgent"
        Effect = "Allow"
        Action = [
          "ssm:UpdateInstanceInformation",
          "ssmmessages:CreateControlChannel",
          "ssmmessages:CreateDataChannel",
          "ssmmessages:OpenControlChannel",
          "ssmmessages:OpenDataChannel",
          "ec2messages:AcknowledgeMessage",
          "ec2messages:DeleteMessage",
          "ec2messages:FailMessage",
          "ec2messages:GetEndpoint",
          "ec2messages:GetMessages",
          "ec2messages:SendReply",
        ]
        Resource = "*"
      },
      {
        # No kms:Decrypt: the AWS managed key aws/ssm already allows callers who may read the parameter.
        Sid      = "ReadOwnSecrets"
        Effect   = "Allow"
        Action   = "ssm:GetParameter"
        Resource = [for k in sort(local.secrets) : "${local.arn_prefix.ssm}:parameter/rebase/${k}"]
      },
      {
        Sid      = "WriteOwnLogs"
        Effect   = "Allow"
        Action   = ["logs:CreateLogStream", "logs:PutLogEvents"]
        Resource = "${local.arn_prefix.logs}:log-group:${local.log_group}:*"
      },
      {
        Sid       = "WriteOwnMetrics"
        Effect    = "Allow"
        Action    = "cloudwatch:PutMetricData"
        Resource  = "*"
        Condition = { StringEquals = { "cloudwatch:namespace" = local.metric_namespace } }
      },
    ]
  })
}

# --- The deploy workflow ---

resource "aws_iam_openid_connect_provider" "github" {
  url            = "https://token.actions.githubusercontent.com"
  client_id_list = ["sts.amazonaws.com"]
}

resource "aws_iam_role" "deploy" {
  name = "rebase-deploy"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Action    = "sts:AssumeRoleWithWebIdentity"
      Principal = { Federated = aws_iam_openid_connect_provider.github.arn }
      Condition = {
        StringEquals = {
          "token.actions.githubusercontent.com:aud" = "sts.amazonaws.com"
          "token.actions.githubusercontent.com:sub" = var.github_subject
        }
      }
    }]
  })
}

resource "aws_iam_role_policy" "deploy" {
  name = "rebase-deploy"
  role = aws_iam_role.deploy.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        # One document on one instance, and its only input is a commit. Not a shell.
        Sid      = "RunTheDeployDocument"
        Effect   = "Allow"
        Action   = "ssm:SendCommand"
        Resource = [aws_ssm_document.deploy.arn, aws_instance.host.arn]
      },
      {
        Sid      = "ReadTheResult"
        Effect   = "Allow"
        Action   = "ssm:GetCommandInvocation"
        Resource = "*" # the call supports nothing narrower
      },
    ]
  })
}
