# ALR-19 (docs/16 §6, docs/19 §10): a monthly cost budget with forecast alerts at US$20 and US$30, sent to the alert
# topic (the topic policy lets budgets.amazonaws.com publish).

resource "aws_budgets_budget" "monthly" {
  name         = "syncbridge-${var.environment}-monthly"
  budget_type  = "COST"
  limit_amount = tostring(var.monthly_limit_usd)
  limit_unit   = "USD"
  time_unit    = "MONTHLY"

  dynamic "notification" {
    for_each = var.forecast_alerts_usd
    content {
      comparison_operator       = "GREATER_THAN"
      threshold                 = notification.value
      threshold_type            = "ABSOLUTE_VALUE"
      notification_type         = "FORECASTED"
      subscriber_sns_topic_arns = [var.alerts_topic_arn]
    }
  }
}
