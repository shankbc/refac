#!/usr/bin/env bash
# Builds the React frontend and syncs it to the S3 bucket Terraform created, then invalidates
# the CloudFront cache so visitors see the new version right away.
#
# Run this once after `terraform apply`, and again any time frontend/ code changes.
# Requires: Node.js, AWS CLI configured (`aws configure`).
set -euo pipefail
cd "$(dirname "$0")"

BUCKET=$(terraform output -raw frontend_bucket_name)
DIST_ID=$(terraform output -raw cloudfront_distribution_id)

echo "==> Building frontend"
(cd ../frontend && npm install && npm run build)

echo "==> Uploading to S3"
aws s3 sync ../frontend/dist "s3://$BUCKET" --delete

echo "==> Invalidating CloudFront cache"
aws cloudfront create-invalidation --distribution-id "$DIST_ID" --paths "/*" >/dev/null

echo "==> Done."
echo "    Frontend URL: $(terraform output -raw frontend_url)"
