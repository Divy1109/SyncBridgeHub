output "queue_arns" {
  description = "All four queue ARNs (for the instance role)."
  value       = concat([for q in aws_sqs_queue.main : q.arn], [for q in aws_sqs_queue.dlq : q.arn])
}

output "queue_names" {
  value = concat([for q in aws_sqs_queue.main : q.name], [for q in aws_sqs_queue.dlq : q.name])
}

output "dlq_names" {
  description = "The two dead-letter queues (ALR-02)."
  value       = [for q in aws_sqs_queue.dlq : q.name]
}

output "commands_queue_name" {
  description = "QUE-01, the ERP commands queue (ALR-03)."
  value       = aws_sqs_queue.main["erp-commands"].name
}
