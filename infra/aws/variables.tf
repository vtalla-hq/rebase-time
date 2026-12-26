variable "region" {
  type    = string
  default = "ca-central-1"
}

variable "instance_type" {
  description = "An arm64 (Graviton) type: the AMI and the Compose binaries are arm64."
  type        = string
  default     = "t4g.medium"

  validation {
    condition     = can(regex("^(t4g|m7g|m8g)\\.", var.instance_type))
    error_message = "Use a t4g, m7g or m8g type. Others need an x86 AMI or cost far more."
  }
}

variable "alert_email" {
  description = "Gets budget and alarm mail. AWS sends a confirmation link for the alarms first."
  type        = string

  validation {
    condition     = can(regex("^[^@ ]+@[^@ ]+$", var.alert_email))
    error_message = "Give one email address."
  }
}

variable "monthly_budget_usd" {
  type    = number
  default = 40
}

variable "repository_url" {
  description = "Public HTTPS clone URL that the instance builds from."
  type        = string

  validation {
    condition     = can(regex("^https://[A-Za-z0-9._/-]+$", var.repository_url))
    error_message = "Use a plain https:// URL. It is placed in a shell script."
  }
}

variable "github_subject" {
  description = "The OIDC subject allowed to deploy: repo:OWNER@OWNER_ID/REPO@REPO_ID:environment:production. Repositories from before July 2026 may still use names without IDs."
  type        = string

  validation {
    condition     = can(regex("^repo:[^*?:/]+/[^*?:/]+:environment:production$", var.github_subject))
    error_message = "Name one repository and the production environment, with no wildcards."
  }
}
