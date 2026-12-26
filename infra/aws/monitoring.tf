resource "aws_cloudwatch_log_group" "containers" {
  name              = local.log_group
  retention_in_days = 14
}

resource "aws_sns_topic" "alerts" {
  name = "rebase-alerts"
}

resource "aws_sns_topic_subscription" "email" {
  topic_arn = aws_sns_topic.alerts.arn
  protocol  = "email"
  endpoint  = var.alert_email
}

locals {
  # Four alarms and two custom metrics fit CloudWatch's free allowance of ten each.
  alarms = {
    host-down = {
      namespace = "AWS/EC2", metric = "StatusCheckFailed", statistic = "Maximum"
      above     = 0, missing = "breaching", dimensions = {}
    }
    cpu-high = {
      namespace = "AWS/EC2", metric = "CPUUtilization", statistic = "Average"
      above     = 85, missing = "missing", dimensions = {}
    }
    memory-high = {
      namespace = local.metric_namespace, metric = "mem_used_percent", statistic = "Average"
      above     = 90, missing = "missing", dimensions = {}
    }
    disk-filling = {
      namespace = local.metric_namespace, metric = "disk_used_percent", statistic = "Maximum"
      above     = 80, missing = "missing", dimensions = { path = "/", fstype = "xfs" }
    }
  }
}

resource "aws_cloudwatch_metric_alarm" "host" {
  for_each            = local.alarms
  alarm_name          = "rebase-${each.key}"
  namespace           = each.value.namespace
  metric_name         = each.value.metric
  statistic           = each.value.statistic
  comparison_operator = "GreaterThanThreshold"
  threshold           = each.value.above
  period              = 300
  evaluation_periods  = 3
  treat_missing_data  = each.value.missing
  dimensions          = merge({ InstanceId = aws_instance.host.id }, each.value.dimensions)
  alarm_actions       = [aws_sns_topic.alerts.arn]
  ok_actions          = [aws_sns_topic.alerts.arn]
}

# Mail only. A budget does not stop anything, and AWS updates it hours behind real spending.
resource "aws_budgets_budget" "monthly" {
  name         = "rebase-monthly"
  budget_type  = "COST"
  limit_amount = tostring(var.monthly_budget_usd)
  limit_unit   = "USD"
  time_unit    = "MONTHLY"

  dynamic "notification" {
    for_each = { ACTUAL = 50, FORECASTED = 100 }
    content {
      notification_type          = notification.key
      threshold                  = notification.value
      threshold_type             = "PERCENTAGE"
      comparison_operator        = "GREATER_THAN"
      subscriber_email_addresses = [var.alert_email]
    }
  }
}
