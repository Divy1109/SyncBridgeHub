output "public_ip" {
  value = module.compute.public_ip
}

output "instance_id" {
  value = module.compute.instance_id
}

output "db_host" {
  value = module.rds.address
}

output "db_master_secret_arn" {
  value = module.rds.master_user_secret_arn
}

output "ecr_repositories" {
  value = module.ecr.repository_urls
}

output "queues" {
  value = module.sqs.queue_names
}

output "alerts_topic_arn" {
  value = module.observability.alerts_topic_arn
}

output "alarm_names" {
  description = "deploy.yml's smoke check fails while any of these is in ALARM."
  value       = module.observability.alarm_names
}
