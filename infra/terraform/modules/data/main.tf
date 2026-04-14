# PostgreSQL (AWS-07) and Valkey (AWS-08) in the data subnets, encrypted, backed up, protected
# from accidental deletion (AWS-16).
#
# RDS manages the master password itself in Secrets Manager (manage_master_user_password): it
# never appears in variables or state. The Valkey auth token must be known to Terraform to create
# the replication group, so it is generated here and is therefore in state — one reason the state
# bucket is private and encrypted (AWS-20).

resource "aws_db_subnet_group" "this" {
  name       = "${var.name}-db"
  subnet_ids = var.subnet_ids
}

resource "aws_db_parameter_group" "this" {
  name   = "${var.name}-postgres${split(".", var.postgres_version)[0]}"
  family = "postgres${split(".", var.postgres_version)[0]}"

  # Reject unencrypted client connections (the JDBC URL uses sslmode=require).
  parameter {
    name  = "rds.force_ssl"
    value = "1"
  }
  parameter {
    name  = "log_min_duration_statement"
    value = "500"
  }
}

resource "aws_db_instance" "this" {
  identifier     = "${var.name}-postgres"
  engine         = "postgres"
  engine_version = var.postgres_version
  instance_class = var.db_instance_class

  db_name                     = var.db_name
  username                    = var.db_username
  manage_master_user_password = true

  allocated_storage     = var.db_allocated_storage
  max_allocated_storage = var.db_allocated_storage * 4
  storage_type          = "gp3"
  storage_encrypted     = true

  db_subnet_group_name   = aws_db_subnet_group.this.name
  vpc_security_group_ids = [var.db_security_group_id]
  parameter_group_name   = aws_db_parameter_group.this.name
  publicly_accessible    = false
  multi_az               = var.db_multi_az

  backup_retention_period         = var.db_backup_retention_days
  backup_window                   = "02:00-03:00"
  maintenance_window              = "sun:03:30-sun:04:30"
  copy_tags_to_snapshot           = true
  deletion_protection             = var.deletion_protection
  skip_final_snapshot             = false
  final_snapshot_identifier       = "${var.name}-postgres-final"
  performance_insights_enabled    = true
  enabled_cloudwatch_logs_exports = ["postgresql"]
  auto_minor_version_upgrade      = true
  # IAM database authentication is available alongside the password (no cost); the app uses the password.
  iam_database_authentication_enabled = true
}

# ---------------------------------------------------------------- Valkey (Redis OSS-compatible; ADR in docs/decisions)
resource "random_password" "redis_auth" {
  length  = 48
  special = false # ElastiCache auth tokens allow only a subset of special characters
}

resource "aws_secretsmanager_secret" "redis_auth" {
  name                    = "${var.name}/redis-auth-token"
  description             = "Valkey AUTH token used by the API (REDIS_PASSWORD)."
  recovery_window_in_days = 7
}

resource "aws_secretsmanager_secret_version" "redis_auth" {
  secret_id     = aws_secretsmanager_secret.redis_auth.id
  secret_string = random_password.redis_auth.result
}

resource "aws_elasticache_subnet_group" "this" {
  name       = "${var.name}-cache"
  subnet_ids = var.subnet_ids
}

resource "aws_elasticache_replication_group" "this" {
  replication_group_id = "${var.name}-cache"
  description          = "Catalogue cache and rate limiting"
  engine               = "valkey"
  engine_version       = var.valkey_version
  node_type            = var.cache_node_type
  port                 = 6379

  num_cache_clusters         = var.cache_replicas + 1
  automatic_failover_enabled = var.cache_replicas > 0
  multi_az_enabled           = var.cache_replicas > 0

  subnet_group_name  = aws_elasticache_subnet_group.this.name
  security_group_ids = [var.redis_security_group_id]

  at_rest_encryption_enabled = true
  transit_encryption_enabled = true
  auth_token                 = random_password.redis_auth.result

  snapshot_retention_limit = 1
  apply_immediately        = false
}
