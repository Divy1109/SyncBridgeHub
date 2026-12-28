# QUE-01–QUE-04 (ADR-0003): FIFO, explicit deduplication IDs, 60 s visibility, 20 s long poll, 14-day retention,
# SSE-SQS, redrive to the DLQ after 10 receives.

locals {
  streams = toset(["erp-commands", "erp-events"])
}

# SSE-SQS (AWS-owned key) instead of a customer-managed KMS key, as ADR-0003 decides.
#trivy:ignore:AVD-AWS-0135
resource "aws_sqs_queue" "dlq" {
  for_each                    = local.streams
  name                        = "${var.prefix}-${each.key}-dlq.fifo"
  fifo_queue                  = true
  content_based_deduplication = false
  message_retention_seconds   = 1209600
  sqs_managed_sse_enabled     = true
}

# SSE-SQS (AWS-owned key) instead of a customer-managed KMS key, as ADR-0003 decides.
#trivy:ignore:AVD-AWS-0135
resource "aws_sqs_queue" "main" {
  for_each                    = local.streams
  name                        = "${var.prefix}-${each.key}.fifo"
  fifo_queue                  = true
  content_based_deduplication = false
  visibility_timeout_seconds  = 60
  receive_wait_time_seconds   = 20
  message_retention_seconds   = 1209600
  sqs_managed_sse_enabled     = true
  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.dlq[each.key].arn
    maxReceiveCount     = 10
  })
}

resource "aws_sqs_queue_redrive_allow_policy" "dlq" {
  for_each  = local.streams
  queue_url = aws_sqs_queue.dlq[each.key].id
  redrive_allow_policy = jsonencode({
    redrivePermission = "byQueue"
    sourceQueueArns   = [aws_sqs_queue.main[each.key].arn]
  })
}
