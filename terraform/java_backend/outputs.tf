output "instance_id" { value = aws_instance.this.id }
output "public_ip" { value = aws_eip.this.public_ip }
output "ecr_repository_url" { value = aws_ecr_repository.app.repository_url }
output "app_parameter_name" { value = local.parameter_name }
output "site_parameter_name" { value = local.site_parameter_name }
