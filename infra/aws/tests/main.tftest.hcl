# Every AWS call is mocked: these tests need no account and create nothing.
mock_provider "aws" {
  mock_data "aws_caller_identity" {
    defaults = { account_id = "123456789012" }
  }
  mock_data "aws_ssm_parameter" {
    defaults = { insecure_value = "ami-0123456789abcdef0" }
  }
  mock_resource "aws_instance" {
    defaults = { arn = "arn:aws:ec2:ca-central-1:123456789012:instance/i-0abc", id = "i-0abc" }
  }
  mock_resource "aws_ssm_document" {
    defaults = { arn = "arn:aws:ssm:ca-central-1:123456789012:document/rebase-deploy" }
  }
  mock_resource "aws_iam_openid_connect_provider" {
    defaults = { arn = "arn:aws:iam::123456789012:oidc-provider/token.actions.githubusercontent.com" }
  }
  mock_resource "aws_sns_topic" {
    defaults = { arn = "arn:aws:sns:ca-central-1:123456789012:rebase-alerts" }
  }
}

variables {
  alert_email    = "nobody@example.com"
  repository_url = "https://example.com/owner/repo.git"
  github_subject = "repo:owner@1/repo@2:environment:production"
}

run "host_is_closed" {
  assert {
    condition     = length(aws_security_group.host.ingress) == 0
    error_message = "The host must have no inbound rule."
  }
  assert {
    condition     = aws_instance.host.metadata_options[0].http_tokens == "required" && aws_instance.host.metadata_options[0].http_put_response_hop_limit == 1
    error_message = "Containers must not reach the instance credentials."
  }
  assert {
    condition     = aws_instance.host.root_block_device[0].encrypted
    error_message = "The disk must be encrypted."
  }
  assert {
    condition     = aws_instance.host.credit_specification[0].cpu_credits == "standard"
    error_message = "Unlimited CPU credits can add an unplanned bill."
  }
}

run "host_role_is_narrow" {
  assert {
    condition = toset([
      for s in jsondecode(aws_iam_role_policy.host.policy).Statement : s.Sid if s.Resource == "*"
    ]) == toset(["SsmAgent", "WriteOwnMetrics"])
    error_message = "Only the calls that accept nothing narrower may use every resource."
  }
  assert {
    condition = one([
      for s in jsondecode(aws_iam_role_policy.host.policy).Statement : s.Resource if s.Sid == "ReadOwnSecrets"
      ]) == [
      "arn:aws:ssm:ca-central-1:123456789012:parameter/rebase/db-password",
      "arn:aws:ssm:ca-central-1:123456789012:parameter/rebase/jwt-secret",
    ]
    error_message = "The host may read its own two secrets and no others."
  }
  assert {
    condition = alltrue([
      for a in flatten([
        for p in [aws_iam_role_policy.host.policy, aws_iam_role_policy.deploy.policy] :
        [for s in jsondecode(p).Statement : s.Action]
      ]) : !strcontains(a, "*")
    ])
    error_message = "No wildcard actions."
  }
}

run "deploy_role_is_narrow" {
  assert {
    condition = one([
      for s in jsondecode(aws_iam_role_policy.deploy.policy).Statement : s.Resource if s.Action == "ssm:SendCommand"
    ]) == [aws_ssm_document.deploy.arn, aws_instance.host.arn]
    error_message = "The workflow may run one document on one instance."
  }
  assert {
    condition = jsondecode(aws_iam_role.deploy.assume_role_policy).Statement[0].Condition.StringEquals == {
      "token.actions.githubusercontent.com:aud" = "sts.amazonaws.com"
      "token.actions.githubusercontent.com:sub" = "repo:owner@1/repo@2:environment:production"
    }
    error_message = "Only the production environment of one repository may assume the role."
  }
}

run "secrets_come_from_parameter_store" {
  assert {
    condition     = alltrue([for p in aws_ssm_parameter.secret : p.type == "SecureString"])
    error_message = "Secrets must be stored encrypted."
  }
  assert {
    condition     = strcontains(aws_ssm_document.deploy.content, "SPRING_PROFILES_ACTIVE=aws")
    error_message = "Compose defaults to the dev profile, which gives a token to anyone."
  }
  assert {
    condition     = jsondecode(aws_ssm_document.deploy.content).parameters.GitSha.allowedPattern == "^[0-9a-f]{40}$"
    error_message = "The commit is placed in a shell script, so it must be checked."
  }
}

run "someone_is_told" {
  assert {
    condition     = alltrue([for n in aws_budgets_budget.monthly.notification : contains(n.subscriber_email_addresses, "nobody@example.com")]) && length(aws_budgets_budget.monthly.notification) == 2
    error_message = "The budget must mail someone."
  }
  assert {
    condition     = alltrue([for a in aws_cloudwatch_metric_alarm.host : a.alarm_actions == toset([aws_sns_topic.alerts.arn])]) && length(aws_cloudwatch_metric_alarm.host) == 4
    error_message = "Every alarm must reach the topic."
  }
}

run "rejects_wildcard_subject" {
  command = plan
  variables { github_subject = "repo:owner/*:environment:production" }
  expect_failures = [var.github_subject]
}

run "rejects_branch_subject" {
  command = plan
  variables { github_subject = "repo:owner/repo:ref:refs/heads/main" }
  expect_failures = [var.github_subject]
}

run "rejects_shell_in_url" {
  command = plan
  variables { repository_url = "https://example.com/$(id)" }
  expect_failures = [var.repository_url]
}

run "rejects_x86" {
  command = plan
  variables { instance_type = "t3.medium" }
  expect_failures = [var.instance_type]
}
