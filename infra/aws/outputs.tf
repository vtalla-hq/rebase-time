output "instance_id" {
  description = "Set as the variable AWS_INSTANCE_ID of the production environment on GitHub."
  value       = aws_instance.host.id
}

output "deploy_role_arn" {
  description = "Set as the secret AWS_DEPLOY_ROLE_ARN of the production environment on GitHub."
  value       = aws_iam_role.deploy.arn
}

output "open_scheduler" {
  description = "Forwards the scheduler to localhost:8080 without opening a port."
  value       = "aws ssm start-session --region ${var.region} --target ${aws_instance.host.id} --document-name AWS-StartPortForwardingSession --parameters portNumber=8080,localPortNumber=8080"
}
