# What you must provide (AWS-23): a domain in a Route 53 hosted zone (app, origin and mail names
# under it), the GitHub repository, and an image tag. Everything else has a cost-conscious default.

variable "environment" {
  type    = string
  default = "production"
}

variable "region" {
  type    = string
  default = "eu-west-2"
}

variable "route53_zone_id" {
  description = "Hosted zone for the domain below (certificate validation, aliases, DKIM)."
  type        = string
}

variable "app_domain" {
  description = "What users open, e.g. book.example.com."
  type        = string
}

variable "origin_domain" {
  description = "ALB origin name used only by CloudFront, e.g. origin.book.example.com."
  type        = string
}

variable "mail_domain" {
  description = "Domain verified in SES for sending, e.g. example.com."
  type        = string
}

variable "email_from" {
  description = "Sender, e.g. \"Smart Booking <no-reply@example.com>\" (must be in mail_domain)."
  type        = string
}

variable "image_tag" {
  description = "Backend image tag in ECR for the initial task definitions (CI deploys later releases)."
  type        = string
}

variable "github_repository" {
  description = "owner/repo whose production environment may deploy."
  type        = string
}

variable "github_environment" {
  type    = string
  default = "production"
}

variable "create_github_oidc_provider" {
  description = "false if the account already has the token.actions.githubusercontent.com provider."
  type        = bool
  default     = true
}

variable "admin_bootstrap_email" {
  description = "First administrator's email (password goes into Secrets Manager); empty to skip."
  type        = string
  default     = ""
}

variable "alarm_email" {
  type    = string
  default = ""
}

variable "vpc_cidr" {
  type    = string
  default = "10.20.0.0/16"
}

variable "nat_gateway_per_az" {
  type    = bool
  default = false
}

variable "postgres_version" {
  type    = string
  default = "18.1"
}

variable "db_instance_class" {
  type    = string
  default = "db.t4g.small"
}

variable "db_multi_az" {
  type    = bool
  default = false
}

variable "db_backup_retention_days" {
  type    = number
  default = 7
}

variable "valkey_version" {
  type    = string
  default = "8.1"
}

variable "cache_node_type" {
  type    = string
  default = "cache.t4g.micro"
}

variable "cache_replicas" {
  type    = number
  default = 0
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

variable "cloudfront_price_class" {
  type    = string
  default = "PriceClass_100"
}

variable "deletion_protection" {
  description = "Protects the database and the ALB. Set false (and apply) only to tear the environment down."
  type        = bool
  default     = true
}

variable "waf_web_acl_arn" {
  description = "Optional WAF web ACL ARN (CLOUDFRONT scope). Recommended for production; standing cost."
  type        = string
  default     = null
}

variable "origin_secret_active" {
  description = "Origin secret slot in use (\"a\" or \"b\"); see modules/edge for rotation."
  type        = string
  default     = "a"
}
