output "app_url" {
  value = module.edge.app_url
}

output "ecr_repository_url" {
  value = module.app.ecr_repository_url
}

output "cluster_name" {
  value = module.app.cluster_name
}

output "api_service" {
  value = module.app.api_service_name
}

output "worker_service" {
  value = module.app.worker_service_name
}

output "api_task_family" {
  value = module.app.api_task_family
}

output "worker_task_family" {
  value = module.app.worker_task_family
}

output "frontend_bucket" {
  value = module.edge.frontend_bucket
}

output "cloudfront_distribution_id" {
  value = module.edge.distribution_id
}

output "github_deploy_role_arn" {
  description = "GitHub environment variable AWS_DEPLOY_ROLE_ARN."
  value       = module.github_oidc.deploy_role_arn
}

output "jwt_secret_arn" {
  description = "Store the JWT signing key here before the first deployment (docs/deployment.md)."
  value       = module.app.jwt_secret_arn
}

output "alarm_topic_arn" {
  value = module.monitoring.alarm_topic_arn
}

output "notification_queue" {
  value = module.messaging.queue_name
}

output "notification_dlq" {
  value = module.messaging.dlq_name
}
