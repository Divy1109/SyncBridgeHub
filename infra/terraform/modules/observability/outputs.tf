output "log_group_arns" {
  value = [for g in aws_cloudwatch_log_group.this : g.arn]
}

output "alerts_topic_arn" {
  value = aws_sns_topic.alerts.arn
}

output "alarm_names" {
  description = "Every alarm this module creates; the deploy smoke check fails if any is in ALARM."
  value = concat(
    [for a in aws_cloudwatch_metric_alarm.hub : a.alarm_name],
    [for a in aws_cloudwatch_metric_alarm.listener_lag : a.alarm_name],
    [for a in aws_cloudwatch_metric_alarm.sqs_dlq : a.alarm_name],
    [aws_cloudwatch_metric_alarm.commands_age.alarm_name, aws_cloudwatch_metric_alarm.api_5xx.alarm_name,
    aws_cloudwatch_metric_alarm.ec2_status.alarm_name],
    [for a in aws_cloudwatch_metric_alarm.rds : a.alarm_name],
  )
}
