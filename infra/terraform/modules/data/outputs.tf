output "db_endpoint" {
  description = "host:port"
  value       = aws_db_instance.this.endpoint
}

output "db_address" {
  value = aws_db_instance.this.address
}

output "db_name" {
  value = aws_db_instance.this.db_name
}

output "db_username" {
  value = aws_db_instance.this.username
}

output "db_master_secret_arn" {
  description = "RDS-managed secret (JSON with username and password)."
  value       = aws_db_instance.this.master_user_secret[0].secret_arn
}

output "redis_host" {
  value = aws_elasticache_replication_group.this.primary_endpoint_address
}

output "redis_auth_secret_arn" {
  value = aws_secretsmanager_secret.redis_auth.arn
}

output "db_instance_id" {
  value = aws_db_instance.this.identifier
}

output "cache_replication_group_id" {
  value = aws_elasticache_replication_group.this.id
}
