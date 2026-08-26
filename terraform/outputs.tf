output "aws_region" {
  value = var.aws_region
}

output "project_name" {
  value = var.project_name
}

output "backend_url" {
  description = "Public URL of the deployed backend API. Set the frontend's API field to this + /api"
  value       = "http://${aws_lb.backend.dns_name}"
}

output "ecr_repository_url" {
  description = "Push backend Docker images here (see deploy-backend.sh)"
  value       = aws_ecr_repository.backend.repository_url
}

output "ecs_cluster_name" {
  value = aws_ecs_cluster.main.name
}

output "ecs_service_name" {
  value = aws_ecs_service.backend.name
}

output "frontend_url" {
  description = "Public URL of the frontend"
  value       = "https://${aws_cloudfront_distribution.frontend.domain_name}"
}

output "frontend_bucket_name" {
  description = "S3 bucket to sync the built frontend into (see deploy-frontend.sh)"
  value       = aws_s3_bucket.frontend.bucket
}

output "cloudfront_distribution_id" {
  description = "Needed to invalidate the CloudFront cache after a frontend deploy"
  value       = aws_cloudfront_distribution.frontend.id
}

output "github_token_secret_name" {
  description = "Secrets Manager secret to populate with a real token before setting planner_provider = \"copilot\""
  value       = aws_secretsmanager_secret.github_token.name
}
