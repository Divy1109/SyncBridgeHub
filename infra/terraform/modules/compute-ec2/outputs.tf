output "instance_id" {
  value = aws_instance.host.id
}

output "public_ip" {
  description = "Point the ops-api domain's A record here (docs/19 §5 step 10)."
  value       = aws_eip.host.public_ip
}
