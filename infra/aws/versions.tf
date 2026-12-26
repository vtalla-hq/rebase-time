terraform {
  required_version = ">= 1.11, < 2.0" # write-only arguments, so secrets stay out of state

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "6.75.0"
    }
    random = {
      source  = "hashicorp/random"
      version = "3.9.1"
    }
  }
}

provider "aws" {
  region = var.region

  default_tags {
    tags = { Project = "rebase" }
  }
}
