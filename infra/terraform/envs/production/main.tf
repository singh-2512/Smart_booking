# Production environment: composes the modules. See docs/deployment.md before running anything —
# `terraform apply` here creates billable resources (AWS-24, AWS-25).
#
#   terraform init -backend-config=backend.hcl
#   terraform plan -var-file=production.tfvars -out=tfplan
#   terraform apply tfplan

terraform {
  required_version = ">= 1.11"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.68.0"
    }
    random = {
      source  = "hashicorp/random"
      version = "~> 3.9.1"
    }
  }

  # Partial configuration: bucket and region come from backend.hcl (see backend.hcl.example).
  backend "s3" {
    key          = "smart-booking/production/terraform.tfstate"
    encrypt      = true
    use_lockfile = true # S3-native state locking (AWS-20)
  }
}

provider "aws" {
  region = var.region
  default_tags {
    tags = local.tags
  }
}

# CloudFront certificates must live in us-east-1.
provider "aws" {
  alias  = "us_east_1"
  region = "us-east-1"
  default_tags {
    tags = local.tags
  }
}

data "aws_caller_identity" "current" {}

locals {
  name       = "smart-booking-${var.environment}"
  account_id = data.aws_caller_identity.current.account_id
  tags = {
    Project     = "smart-booking"
    Environment = var.environment
    ManagedBy   = "terraform"
  }
}

module "network" {
  source             = "../../modules/network"
  name               = local.name
  cidr               = var.vpc_cidr
  nat_gateway_per_az = var.nat_gateway_per_az
}

module "security" {
  source = "../../modules/security"
  name   = local.name
  vpc_id = module.network.vpc_id
}

module "data" {
  source                   = "../../modules/data"
  name                     = local.name
  subnet_ids               = module.network.data_subnet_ids
  db_security_group_id     = module.security.db_sg_id
  redis_security_group_id  = module.security.redis_sg_id
  postgres_version         = var.postgres_version
  db_instance_class        = var.db_instance_class
  db_multi_az              = var.db_multi_az
  db_backup_retention_days = var.db_backup_retention_days
  deletion_protection      = var.deletion_protection
  valkey_version           = var.valkey_version
  cache_node_type          = var.cache_node_type
  cache_replicas           = var.cache_replicas
}

module "messaging" {
  source          = "../../modules/messaging"
  name            = local.name
  mail_domain     = var.mail_domain
  route53_zone_id = var.route53_zone_id
}

module "edge" {
  source = "../../modules/edge"
  providers = {
    aws           = aws
    aws.us_east_1 = aws.us_east_1
  }
  name                  = local.name
  account_id            = local.account_id
  app_domain            = var.app_domain
  origin_domain         = var.origin_domain
  route53_zone_id       = var.route53_zone_id
  vpc_id                = module.network.vpc_id
  public_subnet_ids     = module.network.public_subnet_ids
  alb_security_group_id = module.security.alb_sg_id
  price_class           = var.cloudfront_price_class
  deletion_protection   = var.deletion_protection
  origin_secret_active  = var.origin_secret_active
  waf_web_acl_arn       = var.waf_web_acl_arn
}

module "app" {
  source                   = "../../modules/app"
  name                     = local.name
  account_id               = local.account_id
  app_domain               = var.app_domain
  image_tag                = var.image_tag
  app_subnet_ids           = module.network.app_subnet_ids
  alb_subnet_cidrs         = module.network.public_subnet_cidrs
  api_security_group_id    = module.security.api_sg_id
  worker_security_group_id = module.security.worker_sg_id
  target_group_arn         = module.edge.target_group_arn
  db_endpoint              = module.data.db_endpoint
  db_name                  = module.data.db_name
  db_username              = module.data.db_username
  db_master_secret_arn     = module.data.db_master_secret_arn
  redis_host               = module.data.redis_host
  redis_auth_secret_arn    = module.data.redis_auth_secret_arn
  origin_secret_arn        = module.edge.origin_secret_arn
  queue_name               = module.messaging.queue_name
  queue_arn                = module.messaging.queue_arn
  media_bucket             = module.edge.media_bucket
  media_bucket_arn         = module.edge.media_bucket_arn
  dlq_name                 = module.messaging.dlq_name
  dlq_arn                  = module.messaging.dlq_arn
  ses_identity_arn         = module.messaging.ses_identity_arn
  ses_configuration_set    = module.messaging.ses_configuration_set
  email_from               = var.email_from
  api_min_count            = var.api_min_count
  api_max_count            = var.api_max_count
  worker_count             = var.worker_count
  admin_bootstrap_email    = var.admin_bootstrap_email
}

module "monitoring" {
  source                     = "../../modules/monitoring"
  name                       = local.name
  alarm_email                = var.alarm_email
  alb_arn_suffix             = module.edge.alb_arn_suffix
  target_group_arn_suffix    = module.edge.target_group_arn_suffix
  cluster_name               = module.app.cluster_name
  api_service_name           = module.app.api_service_name
  worker_service_name        = module.app.worker_service_name
  queue_name                 = module.messaging.queue_name
  dlq_name                   = module.messaging.dlq_name
  db_instance_id             = module.data.db_instance_id
  cache_replication_group_id = module.data.cache_replication_group_id
}

module "github_oidc" {
  source               = "../../modules/github-oidc"
  name                 = local.name
  region               = var.region
  account_id           = local.account_id
  create_oidc_provider = var.create_github_oidc_provider
  github_repository    = var.github_repository
  github_environment   = var.github_environment
  ecr_repository_arn   = module.app.ecr_repository_arn
  cluster_name         = module.app.cluster_name
  service_names        = [module.app.api_service_name, module.app.worker_service_name]
  task_role_arns       = module.app.task_role_arns
  frontend_bucket_arn  = module.edge.frontend_bucket_arn
  distribution_arn     = module.edge.distribution_arn
}
