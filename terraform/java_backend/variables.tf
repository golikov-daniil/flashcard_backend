variable "region" {
  type    = string
  default = "us-west-2"
}

variable "name" {
  description = "Unique prefix for this deployment's AWS resources."
  type        = string
  default     = "flashcard-backend"
}

variable "s3_bucket_name" {
  description = "Existing S3 bucket for card images."
  type        = string
}

variable "instance_type" {
  description = "x86_64 EC2 instance type; size according to measured memory and load."
  type        = string
  default     = "t3.small"
}

variable "root_volume_gb" {
  type    = number
  default = 20
  validation {
    condition     = var.root_volume_gb >= 8
    error_message = "The root volume must be at least 8 GiB."
  }
}

variable "table_names" {
  description = "Existing DynamoDB tables in the selected region."
  type = object({
    users            = string
    user_identifiers = string
    decks            = string
    cards            = string
  })
  default = {
    users            = "flashcard-users"
    user_identifiers = "flashcard-user-identifiers"
    decks            = "flashcard-decks"
    cards            = "flashcard-cards"
  }
}
