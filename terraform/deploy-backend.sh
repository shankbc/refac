#!/usr/bin/env bash
# Builds the backend Docker image, pushes it to the ECR repo Terraform created, and forces
# ECS to redeploy with the new image.
#
# Run this once after `terraform apply` (to get the first image in), and again any time
# backend/ code changes. Requires: Docker running, AWS CLI configured (`aws configure`).
set -euo pipefail
cd "$(dirname "$0")"

REGION=$(terraform output -raw aws_region)
ECR_URL=$(terraform output -raw ecr_repository_url)
CLUSTER=$(terraform output -raw ecs_cluster_name)
SERVICE=$(terraform output -raw ecs_service_name)

echo "==> Building image"
docker build -t "$ECR_URL:latest" ../backend

echo "==> Logging in to ECR"
aws ecr get-login-password --region "$REGION" | docker login --username AWS --password-stdin "$ECR_URL"

echo "==> Pushing image"
docker push "$ECR_URL:latest"

echo "==> Forcing ECS to redeploy"
aws ecs update-service --cluster "$CLUSTER" --service "$SERVICE" --force-new-deployment --region "$REGION" >/dev/null

echo "==> Done. New tasks take a minute or two to become healthy behind the load balancer."
echo "    Backend URL: $(terraform output -raw backend_url)"
