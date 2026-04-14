variable "name" {
  description = "Name prefix, e.g. smart-booking-production."
  type        = string
}

variable "cidr" {
  description = "VPC CIDR (/16)."
  type        = string
  default     = "10.20.0.0/16"
}

variable "nat_gateway_per_az" {
  description = "One NAT gateway per AZ (resilient, ~2x cost) instead of a single shared one."
  type        = bool
  default     = false
}
