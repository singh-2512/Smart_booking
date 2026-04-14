variable "name" {
  type = string
}

variable "mail_domain" {
  description = "Domain emails are sent from (verified in SES with DKIM), e.g. example.com."
  type        = string
}

variable "route53_zone_id" {
  description = "Hosted zone of mail_domain, for the DKIM records."
  type        = string
}
