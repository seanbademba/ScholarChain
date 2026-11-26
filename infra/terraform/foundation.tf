terraform {
  required_version = ">= 1.10.0, < 2.0.0"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "= 6.74.0"
    }
  }
  backend "s3" {
    region       = "us-east-1"
    encrypt      = true
    use_lockfile = true
  }
}

provider "aws" {
  region              = "us-east-1"
  allowed_account_ids = [var.account_id]
  default_tags {
    tags = {
      Project     = "ScholarChain"
      Environment = var.environment
      CostCenter  = "CS441"
      ManagedBy   = "Terraform"
    }
  }
}

data "aws_partition" "current" {}

locals {
  name        = "scholarchain-${var.environment}"
  region      = "us-east-1"
  partition   = data.aws_partition.current.partition
  bucket_name = "${local.name}-${var.account_id}-data"
  bucket_arn  = "arn:${local.partition}:s3:::${local.bucket_name}"
  zones       = ["raw", "curated", "graph", "semantic-context", "rag", "artifacts", "logs", "reports"]
  table_names = toset(["RunLedger", "EntityLinkCache", "QuerySession", "EvidenceBundle", "ArtifactRegistry"])
  due_index   = "due-jobs"
  protected   = var.environment != "course"
  roles       = { query = 8080, jobs = 8081, read = 8082 }
  vector_indexes = toset([
    "researcher-profile-v1", "collaboration-community-v1", "paper-abstract-v1",
    "collaboration-path-v1", "topic-institution-summary-v1"
  ])
}

resource "aws_budgets_budget" "cumulative" {
  count             = var.budget_alert_email == null ? 0 : 1
  name              = "${local.name}-cumulative"
  budget_type       = "COST"
  limit_amount      = "25"
  limit_unit        = "USD"
  time_unit         = "CUSTOM"
  time_period_start = var.budget_start
  time_period_end   = var.budget_end

  cost_filter {
    name   = "TagKeyValue"
    values = ["user:Project$ScholarChain"]
  }
  notification {
    comparison_operator        = "GREATER_THAN"
    threshold                  = 80
    threshold_type             = "PERCENTAGE"
    notification_type          = "FORECASTED"
    subscriber_email_addresses = [var.budget_alert_email]
  }
  dynamic "notification" {
    for_each = toset([20, 40, 60, 80, 100])
    content {
      comparison_operator        = "GREATER_THAN"
      threshold                  = notification.value
      threshold_type             = "PERCENTAGE"
      notification_type          = "ACTUAL"
      subscriber_email_addresses = [var.budget_alert_email]
    }
  }
}
