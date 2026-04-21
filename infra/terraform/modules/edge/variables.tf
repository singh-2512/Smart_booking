variable "name" {
  type = string
}

variable "account_id" {
  type = string
}

variable "app_domain" {
  description = "Public hostname users open, e.g. book.example.com (CloudFront)."
  type        = string
}

variable "origin_domain" {
  description = "Hostname of the ALB origin, e.g. origin.book.example.com. Only CloudFront uses it."
  type        = string
}

variable "route53_zone_id" {
  description = "Hosted zone containing app_domain and origin_domain (DNS validation and aliases)."
  type        = string
}

variable "vpc_id" {
  type = string
}

variable "public_subnet_ids" {
  type = list(string)
}

variable "alb_security_group_id" {
  type = string
}

variable "price_class" {
  description = "PriceClass_100 (North America, Europe) is the cheapest."
  type        = string
  default     = "PriceClass_100"
}

variable "waf_web_acl_arn" {
  description = "Optional AWS WAF web ACL (CLOUDFRONT scope, us-east-1) for the distribution; null for none."
  type        = string
  default     = null
}

variable "deletion_protection" {
  type    = bool
  default = true
}

variable "origin_secret_generations" {
  description = "Generation per origin-secret slot; bump one to regenerate that slot's value."
  type        = map(number)
  default     = { a = 1, b = 1 }
}

variable "origin_secret_active" {
  description = "Slot CloudFront sends and the API trusts (\"a\" or \"b\")."
  type        = string
  default     = "a"
  validation {
    condition     = contains(["a", "b"], var.origin_secret_active)
    error_message = "origin_secret_active must be \"a\" or \"b\"."
  }
}

variable "content_security_policy" {
  description = "Content-Security-Policy for every response (SEC-14). Keep in step with frontend/security-headers.conf, which adds the same policy locally."
  type        = string
  default     = "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; font-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'; upgrade-insecure-requests"
}
