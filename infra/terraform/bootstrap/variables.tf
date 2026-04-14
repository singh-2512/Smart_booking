variable "region" {
  description = "Region of the state bucket (usually the deployment region)."
  type        = string
  default     = "eu-west-2"
}

variable "name_prefix" {
  description = "Prefix for the bucket name; the account id is appended so the name is globally unique."
  type        = string
  default     = "smart-booking"
}
