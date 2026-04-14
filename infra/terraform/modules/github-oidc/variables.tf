variable "name" {
  type = string
}

variable "region" {
  type = string
}

variable "account_id" {
  type = string
}

variable "create_oidc_provider" {
  description = "Create the account's GitHub OIDC provider (only one may exist per account)."
  type        = bool
  default     = true
}

variable "github_repository" {
  description = "owner/repo allowed to assume the deploy role."
  type        = string
}

variable "github_environment" {
  description = "Protected GitHub environment required in the token's subject."
  type        = string
  default     = "production"
}

variable "ecr_repository_arn" {
  type = string
}

variable "cluster_name" {
  type = string
}

variable "service_names" {
  type = list(string)
}

variable "task_role_arns" {
  type = list(string)
}

variable "frontend_bucket_arn" {
  type = string
}

variable "distribution_arn" {
  type = string
}
