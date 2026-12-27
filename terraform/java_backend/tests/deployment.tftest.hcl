mock_provider "aws" {
  mock_data "aws_partition" {
    defaults = { partition = "aws" }
  }
  mock_data "aws_caller_identity" {
    defaults = { account_id = "123456789012" }
  }
  mock_data "aws_ssm_parameter" {
    defaults = { value = "ami-0123456789abcdef0" }
  }
  mock_data "aws_subnets" {
    defaults = { ids = ["subnet-0123456789abcdef0"] }
  }
}

variables {
  s3_bucket_name = "example-flashcard-images"
}

run "https_with_elastic_ip" {
  command = plan

  assert {
    condition     = aws_eip.this.domain == "vpc" && output.site_parameter_name == "/flashcard-backend/site-address"
    error_message = "The deployment must allocate an Elastic IP and use the external SSM hostname parameter."
  }
}

run "custom_parameter_prefix" {
  command = plan

  variables {
    name = "example"
  }

  assert {
    condition     = output.site_parameter_name == "/example/site-address"
    error_message = "The SSM hostname parameter name must follow the deployment prefix."
  }
}
