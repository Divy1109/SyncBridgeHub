# Log groups (docs/16 §2: 14-day retention), the alert topic, alarms ALR-xx (docs/16 §6) and the SyncBridge-Overview
# dashboard (docs/16 §8). Hub metrics arrive in the SyncBridge namespace through Micrometer's CloudWatch registry:
# a gauge is published as "<name>.value", a counter as "<name>.count", with one dimension per tag
# (docs/16 §3.1 allow-list). Missing data is "not breaching": a hub that is down is caught by ALR-16 and EC2 checks.

locals {
  ns   = "SyncBridge"
  tags = { environment = var.environment }
  # dimensions every hub metric carries (management.metrics.tags in application-aws.yaml)
  dims = { environment = var.environment }

  # ALR id => alarm on one hub metric (docs/16 §6). period in seconds.
  hub_alarms = {
    "ALR-01-dlq-open"           = { metric = "syncbridge.dlq.open.value", stat = "Maximum", op = "GreaterThanThreshold", threshold = 0, periods = 1, period = 300, sev = "P2", runbook = "RB-01" }
    "ALR-05-inbox-quarantined"  = { metric = "syncbridge.inbox.quarantined.value", stat = "Maximum", op = "GreaterThanThreshold", threshold = 0, periods = 1, period = 300, sev = "P2", runbook = "RB-02" }
    "ALR-06-inbox-oldest-age"   = { metric = "syncbridge.inbox.oldest.age.seconds.value", stat = "Maximum", op = "GreaterThanThreshold", threshold = 300, periods = 2, period = 300, sev = "P2", runbook = "RB-02" }
    "ALR-07-outbox-oldest-age"  = { metric = "syncbridge.outbox.oldest.age.seconds.value", stat = "Maximum", op = "GreaterThanThreshold", threshold = 60, periods = 3, period = 60, sev = "P2", runbook = "RB-03" }
    "ALR-08-saga-stuck"         = { metric = "syncbridge.saga.stuck.value", stat = "Maximum", op = "GreaterThanThreshold", threshold = 0, periods = 1, period = 300, sev = "P2", runbook = "RB-04" }
    "ALR-09-governor-share-low" = { metric = "syncbridge.governor.remaining.share.percent.value", stat = "Minimum", op = "LessThanThreshold", threshold = 20, periods = 1, period = 300, sev = "P3", runbook = "RB-08" }
    "ALR-09-governor-paused"    = { metric = "syncbridge.governor.limit.paused.value", stat = "Maximum", op = "GreaterThanThreshold", threshold = 0, periods = 1, period = 60, sev = "P1", runbook = "RB-08" }
    "ALR-10-erp-circuit-open"   = { metric = "syncbridge.erp.circuit.open.value", stat = "Minimum", op = "GreaterThanThreshold", threshold = 0, periods = 5, period = 60, sev = "P2", runbook = "RB-07" }
    "ALR-11-sf-write-failed"    = { metric = "syncbridge.sf.write.failed.count", stat = "Sum", op = "GreaterThanThreshold", threshold = 0, periods = 1, period = 900, sev = "P2", runbook = "RB-04" }
    "ALR-12-recon-stale"        = { metric = "syncbridge.recon.last.success.age.hours.value", stat = "Maximum", op = "GreaterThanThreshold", threshold = 26, periods = 1, period = 900, sev = "P2", runbook = "RB-14" }
    "ALR-14-auth-failures"      = { metric = "syncbridge.api.auth.failures.count", stat = "Sum", op = "GreaterThanThreshold", threshold = 20, periods = 1, period = 300, sev = "P2", runbook = "docs/16 §9" }
    "ALR-15-certificate-expiry" = { metric = "syncbridge.certificates.min.days.left.value", stat = "Minimum", op = "LessThanThreshold", threshold = 30, periods = 1, period = 3600, sev = "P3", runbook = "RB-09 / RB-10" }
    "ALR-16-loop-heartbeat"     = { metric = "syncbridge.loops.heartbeat.max.age.seconds.value", stat = "Maximum", op = "GreaterThanThreshold", threshold = 120, periods = 2, period = 60, sev = "P1", runbook = "RB-05" }
    "ALR-18-flow-paused-long"   = { metric = "syncbridge.flows.paused.max.age.seconds.value", stat = "Maximum", op = "GreaterThanThreshold", threshold = 7200, periods = 1, period = 900, sev = "P3", runbook = "RB-15" }
    "ALR-20-event-delivery-70"  = { metric = "syncbridge.sf.event.deliveries.used.percent.value", stat = "Maximum", op = "GreaterThanThreshold", threshold = 70, periods = 1, period = 900, sev = "P3", runbook = "RB-08" }
    "ALR-20-event-delivery-90"  = { metric = "syncbridge.sf.event.deliveries.used.percent.value", stat = "Maximum", op = "GreaterThanThreshold", threshold = 90, periods = 1, period = 900, sev = "P2", runbook = "RB-08" }
  }

  channels = ["/data/AccountChangeEvent", "/data/OpportunityChangeEvent", "/event/SB_Order_Submitted__e"]
}

# Log data is masked at source (docs/14 §7); a customer-managed KMS key is not used in the demo.
#trivy:ignore:AVD-AWS-0017
resource "aws_cloudwatch_log_group" "this" {
  for_each          = toset(var.services)
  name              = "${var.path}/${each.key}"
  retention_in_days = 14
}

# Not encrypted: CloudWatch alarms cannot publish to a topic under the AWS-managed SNS key, and a customer-managed key
# costs US$1 a month for messages that carry only alarm names and states.
#trivy:ignore:AVD-AWS-0095
resource "aws_sns_topic" "alerts" {
  name = "syncbridge-${var.environment}-alerts"
}

data "aws_iam_policy_document" "alerts" {
  statement {
    sid       = "CloudWatchAndBudgetsPublish"
    actions   = ["sns:Publish"]
    resources = [aws_sns_topic.alerts.arn]
    principals {
      type        = "Service"
      identifiers = ["cloudwatch.amazonaws.com", "budgets.amazonaws.com"]
    }
  }
}

resource "aws_sns_topic_policy" "alerts" {
  arn    = aws_sns_topic.alerts.arn
  policy = data.aws_iam_policy_document.alerts.json
}

# The address comes from a git-ignored tfvars file (docs/16 §6); AWS sends a confirmation mail before delivery starts.
resource "aws_sns_topic_subscription" "email" {
  count     = var.alert_email == "" ? 0 : 1
  topic_arn = aws_sns_topic.alerts.arn
  protocol  = "email"
  endpoint  = var.alert_email
}

resource "aws_cloudwatch_metric_alarm" "hub" {
  for_each            = local.hub_alarms
  alarm_name          = "syncbridge-${var.environment}-${each.key}"
  alarm_description   = "${each.value.sev} · runbook ${each.value.runbook} (docs/16 §6, §7)"
  namespace           = local.ns
  metric_name         = each.value.metric
  dimensions          = local.dims
  statistic           = each.value.stat
  comparison_operator = each.value.op
  threshold           = each.value.threshold
  period              = each.value.period
  evaluation_periods  = each.value.periods
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alerts.arn]
  ok_actions          = [aws_sns_topic.alerts.arn]
}

# ALR-04: listener lag per channel, warn > 1 h (P2) and critical > 12 h (P1, NFR-05).
resource "aws_cloudwatch_metric_alarm" "listener_lag" {
  for_each = { for pair in setproduct(local.channels, ["warn", "critical"]) : "${pair[0]}|${pair[1]}" => {
    channel   = pair[0]
    level     = pair[1]
    threshold = pair[1] == "warn" ? 3600 : 43200
  } }
  alarm_name          = "syncbridge-${var.environment}-ALR-04-listener-lag-${each.value.level}-${replace(trimprefix(each.value.channel, "/"), "/", "-")}"
  alarm_description   = "${each.value.level == "warn" ? "P2" : "P1"} · runbook RB-06 (docs/16 §6)"
  namespace           = local.ns
  metric_name         = "syncbridge.listener.lag.seconds.value"
  dimensions          = merge(local.dims, { channel = each.value.channel })
  statistic           = "Maximum"
  comparison_operator = "GreaterThanThreshold"
  threshold           = each.value.threshold
  period              = 300
  evaluation_periods  = 1
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alerts.arn]
  ok_actions          = [aws_sns_topic.alerts.arn]
}

# ALR-02: SQS DLQ visible > 0 for 3 × 5 min (the ingestor is not draining it).
resource "aws_cloudwatch_metric_alarm" "sqs_dlq" {
  for_each            = toset(var.dlq_names)
  alarm_name          = "syncbridge-${var.environment}-ALR-02-${trimsuffix(each.key, ".fifo")}"
  alarm_description   = "P2 · runbook RB-01 (docs/16 §6)"
  namespace           = "AWS/SQS"
  metric_name         = "ApproximateNumberOfMessagesVisible"
  dimensions          = { QueueName = each.key }
  statistic           = "Maximum"
  comparison_operator = "GreaterThanThreshold"
  threshold           = 0
  period              = 300
  evaluation_periods  = 3
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alerts.arn]
  ok_actions          = [aws_sns_topic.alerts.arn]
}

# ALR-03: commands queue oldest message > 10 min for 2 × 5 min.
resource "aws_cloudwatch_metric_alarm" "commands_age" {
  alarm_name          = "syncbridge-${var.environment}-ALR-03-commands-oldest-age"
  alarm_description   = "P2 · runbook RB-03 / RB-07 (docs/16 §6)"
  namespace           = "AWS/SQS"
  metric_name         = "ApproximateAgeOfOldestMessage"
  dimensions          = { QueueName = var.commands_queue_name }
  statistic           = "Maximum"
  comparison_operator = "GreaterThanThreshold"
  threshold           = 600
  period              = 300
  evaluation_periods  = 2
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alerts.arn]
  ok_actions          = [aws_sns_topic.alerts.arn]
}

# ALR-13: ops-api 5xx > 5% of requests over 5 min, at least 20 requests. Micrometer's http.server.requests timer is
# not on the allow-list, so the ratio uses two counters the ops filter keeps (syncbridge.api.requests and
# syncbridge.api.server.errors).
resource "aws_cloudwatch_metric_alarm" "api_5xx" {
  alarm_name          = "syncbridge-${var.environment}-ALR-13-ops-api-5xx"
  alarm_description   = "P2 · docs/16 §9 (docs/16 §6)"
  comparison_operator = "GreaterThanThreshold"
  threshold           = 5
  evaluation_periods  = 1
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alerts.arn]
  ok_actions          = [aws_sns_topic.alerts.arn]

  metric_query {
    id          = "ratio"
    expression  = "IF(requests >= 20, 100 * errors / requests, 0)"
    label       = "5xx percent"
    return_data = true
  }
  metric_query {
    id = "errors"
    metric {
      namespace   = local.ns
      metric_name = "syncbridge.api.server.errors.count"
      dimensions  = local.dims
      stat        = "Sum"
      period      = 300
    }
  }
  metric_query {
    id = "requests"
    metric {
      namespace   = local.ns
      metric_name = "syncbridge.api.requests.count"
      dimensions  = local.dims
      stat        = "Sum"
      period      = 300
    }
  }
}

# ALR-17: RDS CPU credits < 20 or free storage < 2 GB, 2 × 5 min.
resource "aws_cloudwatch_metric_alarm" "rds" {
  for_each = {
    "cpu-credits"  = { metric = "CPUCreditBalance", threshold = 20 }
    "free-storage" = { metric = "FreeStorageSpace", threshold = 2147483648 }
  }
  alarm_name          = "syncbridge-${var.environment}-ALR-17-rds-${each.key}"
  alarm_description   = "P2 · docs/16 §10 (docs/16 §6)"
  namespace           = "AWS/RDS"
  metric_name         = each.value.metric
  dimensions          = { DBInstanceIdentifier = var.db_instance_identifier }
  statistic           = "Minimum"
  comparison_operator = "LessThanThreshold"
  threshold           = each.value.threshold
  period              = 300
  evaluation_periods  = 2
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alerts.arn]
  ok_actions          = [aws_sns_topic.alerts.arn]
}

# Host health (docs/16 §3.1 AWS-provided metrics); not an ALR row, but the deploy smoke check reads it.
resource "aws_cloudwatch_metric_alarm" "ec2_status" {
  alarm_name          = "syncbridge-${var.environment}-host-status-check"
  alarm_description   = "P1 · instance or system check failed · runbook RB-05"
  namespace           = "AWS/EC2"
  metric_name         = "StatusCheckFailed"
  dimensions          = { InstanceId = var.instance_id }
  statistic           = "Maximum"
  comparison_operator = "GreaterThanThreshold"
  threshold           = 0
  period              = 60
  evaluation_periods  = 2
  treat_missing_data  = "breaching"
  alarm_actions       = [aws_sns_topic.alerts.arn]
  ok_actions          = [aws_sns_topic.alerts.arn]
}

resource "aws_cloudwatch_dashboard" "overview" {
  dashboard_name = "SyncBridge-Overview"
  dashboard_body = jsonencode({
    widgets = [
      for i, w in [
        { title = "Listener lag per channel (s)", metrics = [for c in local.channels : [local.ns, "syncbridge.listener.lag.seconds.value", "environment", var.environment, "channel", c]] },
        { title = "Inbox oldest age (s) and quarantined", metrics = [[local.ns, "syncbridge.inbox.oldest.age.seconds.value", "environment", var.environment], [local.ns, "syncbridge.inbox.quarantined.value", "environment", var.environment, { yAxis = "right" }]] },
        { title = "Outbox oldest unpublished age (s)", metrics = [[local.ns, "syncbridge.outbox.oldest.age.seconds.value", "environment", var.environment]] },
        { title = "DLQ open and SQS DLQ depth", metrics = concat([[local.ns, "syncbridge.dlq.open.value", "environment", var.environment]], [for q in var.dlq_names : ["AWS/SQS", "ApproximateNumberOfMessagesVisible", "QueueName", q]]) },
        { title = "Stuck sagas and saga outcomes", metrics = concat([[local.ns, "syncbridge.saga.stuck.value", "environment", var.environment]], [for o in ["COMPLETED", "COMPENSATED", "NEEDS_ATTENTION"] : [local.ns, "syncbridge.saga.completed.count", "environment", var.environment, "outcome", o, { stat = "Sum", yAxis = "right" }]]) },
        { title = "Governor share (%) and API calls by lane", metrics = concat([[local.ns, "syncbridge.governor.remaining.share.percent.value", "environment", var.environment]], [for l in ["LIVE", "REPAIR", "BACKFILL"] : [local.ns, "syncbridge.sf.api.calls.count", "environment", var.environment, "lane", l, { stat = "Sum", yAxis = "right" }]]) },
        { title = "Event delivery allocation used (%)", metrics = [[local.ns, "syncbridge.sf.event.deliveries.used.percent.value", "environment", var.environment]] },
        { title = "ERP circuit open (0/1)", metrics = [[local.ns, "syncbridge.erp.circuit.open.value", "environment", var.environment]] },
        { title = "ops-api 5xx and auth failures", metrics = [[local.ns, "syncbridge.api.server.errors.count", "environment", var.environment, { stat = "Sum" }], [local.ns, "syncbridge.api.auth.failures.count", "environment", var.environment, { stat = "Sum" }]] },
        { title = "RDS CPU credits", metrics = [["AWS/RDS", "CPUCreditBalance", "DBInstanceIdentifier", var.db_instance_identifier]] },
        ] : {
        type   = "metric"
        x      = (i % 2) * 12
        y      = floor(i / 2) * 6
        width  = 12
        height = 6
        properties = {
          title   = w.title
          region  = var.region
          view    = "timeSeries"
          stat    = "Maximum"
          period  = 300
          metrics = w.metrics
        }
      }
    ]
  })
}
