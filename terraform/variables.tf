variable "aws_region" {
  description = "AWS region to deploy into"
  type        = string
  default     = "us-east-1"
}

variable "project_name" {
  description = "Short name used to prefix and tag every resource this creates"
  type        = string
  default     = "refactorai"
}

variable "container_port" {
  description = "Port the backend Spring Boot app listens on inside the container"
  type        = number
  default     = 8080
}

variable "task_cpu" {
  description = "Fargate task CPU units: 256 = 0.25 vCPU, 512 = 0.5 vCPU, 1024 = 1 vCPU"
  type        = string
  default     = "512"
}

variable "task_memory" {
  description = "Fargate task memory, in MB. Must be a valid pairing for task_cpu — see AWS's Fargate CPU/memory table if you change either."
  type        = string
  default     = "1024"
}

variable "desired_count" {
  description = "Number of backend tasks to keep running"
  type        = number
  default     = 1
}

variable "planner_provider" {
  description = "Which AI planner the deployed backend uses: 'local' (rule-based, no external calls, no token needed) or 'copilot' (needs the github-token secret populated — see README.md)"
  type        = string
  default     = "local"

  validation {
    condition     = contains(["local", "copilot"], var.planner_provider)
    error_message = "planner_provider must be either \"local\" or \"copilot\"."
  }
}
