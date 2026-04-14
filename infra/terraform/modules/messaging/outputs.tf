output "queue_name" {
  value = aws_sqs_queue.notifications.name
}

output "queue_arn" {
  value = aws_sqs_queue.notifications.arn
}

output "dlq_name" {
  value = aws_sqs_queue.dlq.name
}

output "dlq_arn" {
  value = aws_sqs_queue.dlq.arn
}

output "ses_identity_arn" {
  value = aws_sesv2_email_identity.domain.arn
}

output "ses_configuration_set" {
  value = aws_sesv2_configuration_set.this.configuration_set_name
}
