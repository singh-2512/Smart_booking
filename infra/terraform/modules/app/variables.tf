variable "name" {
  type = string
}

variable "account_id" {
  type = string
}

variable "app_domain" {
  type = string
}

variable "image_tag" {
  description = "Backend image tag in ECR (CI uses the git SHA). Only the initial task definitions use it."
  type        = string
}

variable "adot_image" {
  description = "AWS Distro for OpenTelemetry collector sidecar."
  type        = string
  default     = "public.ecr.aws/aws-observability/aws-otel-collector:v0.50.0"
}

variable "app_subnet_ids" {
  type = list(string)
}

variable "alb_subnet_cidrs" {
  description = "CIDRs the ALB sends from: the API's trusted proxies."
  type        = list(string)
}

variable "api_security_group_id" {
  type = string
}

variable "worker_security_group_id" {
  type = string
}

variable "target_group_arn" {
  type = string
}

variable "db_endpoint" {
  type = string
}

variable "db_name" {
  type = string
}

variable "db_username" {
  type = string
}

variable "db_master_secret_arn" {
  type = string
}

variable "redis_host" {
  type = string
}

variable "redis_auth_secret_arn" {
  type = string
}

variable "origin_secret_arn" {
  type = string
}

variable "queue_name" {
  type = string
}

variable "queue_arn" {
  type = string
}

variable "media_bucket" {
  description = "Bucket for resource photographs (RES-12); the API writes media/resources/*."
  type        = string
}

variable "media_bucket_arn" {
  type = string
}

variable "dlq_name" {
  type = string
}

variable "dlq_arn" {
  type = string
}

variable "ses_identity_arn" {
  type = string
}

variable "ses_configuration_set" {
  type = string
}

variable "email_from" {
  description = "Sender address in the verified SES domain, e.g. \"Smart Booking <no-reply@example.com>\"."
  type        = string
}

variable "api_cpu" {
  type    = number
  default = 512
}

variable "api_memory" {
  type    = number
  default = 1024
}

variable "worker_cpu" {
  type    = number
  default = 512
}

variable "worker_memory" {
  type    = number
  default = 1024
}

variable "api_min_count" {
  type    = number
  default = 2
}

variable "api_max_count" {
  type    = number
  default = 4
}

variable "worker_count" {
  type    = number
  default = 1
}

variable "log_retention_days" {
  type    = number
  default = 30
}

variable "admin_bootstrap_email" {
  description = "Email of the first administrator to create at API start-up; empty to skip."
  type        = string
  default     = ""
}

variable "enable_execute_command" {
  description = "ECS Exec into running tasks (needs the SSM agent permissions; off by default)."
  type        = bool
  default     = false
}
