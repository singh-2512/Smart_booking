variable "name" {
  type = string
}

variable "subnet_ids" {
  description = "Data-tier subnets (no internet route)."
  type        = list(string)
}

variable "db_security_group_id" {
  type = string
}

variable "redis_security_group_id" {
  type = string
}

variable "postgres_version" {
  description = "Must be offered by RDS in the region: aws rds describe-db-engine-versions --engine postgres."
  type        = string
  default     = "18.1"
}

variable "db_instance_class" {
  type    = string
  default = "db.t4g.small"
}

variable "db_allocated_storage" {
  description = "GiB; storage autoscaling allows up to 4x."
  type        = number
  default     = 20
}

variable "db_multi_az" {
  description = "Standby in a second AZ (roughly doubles the RDS cost)."
  type        = bool
  default     = false
}

variable "db_backup_retention_days" {
  type    = number
  default = 7
}

variable "db_name" {
  type    = string
  default = "smartbooking"
}

variable "db_username" {
  type    = string
  default = "smartbooking"
}

variable "deletion_protection" {
  description = "Protect the database from terraform destroy; set false only to tear an environment down."
  type        = bool
  default     = true
}

variable "valkey_version" {
  description = "Must be offered by ElastiCache: aws elasticache describe-cache-engine-versions --engine valkey."
  type        = string
  default     = "8.1"
}

variable "cache_node_type" {
  type    = string
  default = "cache.t4g.micro"
}

variable "cache_replicas" {
  description = "Read replicas; 1 or more enables automatic failover across AZs."
  type        = number
  default     = 0
}
