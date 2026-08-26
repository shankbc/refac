# Holds the GitHub token the deployed backend uses when planner_provider = "copilot".
#
# The real token value is intentionally NOT set here — never put a real credential in a .tf
# file, a .tfvars file, or a variable default, since all of those tend to end up committed to
# git. Terraform creates the secret with a harmless placeholder value; you set the real value
# afterwards with the AWS CLI (see README.md). The lifecycle block below tells Terraform to
# stop caring about the secret's value after creation, so a later `terraform apply` won't
# stomp the real token back to the placeholder.

resource "aws_secretsmanager_secret" "github_token" {
  name        = "${var.project_name}/github-token"
  description = "GitHub token with Copilot access, read by CopilotSdkPlannerClient. Set the real value with: aws secretsmanager put-secret-value --secret-id <name> --secret-string <token>"

  tags = { Name = "${var.project_name}-github-token" }
}

resource "aws_secretsmanager_secret_version" "github_token_placeholder" {
  secret_id     = aws_secretsmanager_secret.github_token.id
  secret_string = "REPLACE_ME_VIA_AWS_CLI"

  lifecycle {
    ignore_changes = [secret_string]
  }
}
