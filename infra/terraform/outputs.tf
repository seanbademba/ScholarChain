output "account_id" {
  value = var.account_id
}

output "environment" {
  value = var.environment
}

output "data_bucket" {
  value = aws_s3_bucket.lake.bucket
}

output "vector_bucket" {
  value = aws_s3vectors_vector_bucket.semantic.vector_bucket_name
}

output "vector_indexes" {
  value = { for name, index in aws_s3vectors_index.semantic : name => index.index_arn }
}

output "operational_tables" {
  value = { for kind, table in aws_dynamodb_table.operational : kind => table.name }
}

output "service_state_table" {
  value = aws_dynamodb_table.service_state.name
}

output "due_index" {
  value = local.due_index
}

output "ecr_repositories" {
  value = { for role, repo in aws_ecr_repository.role : role => repo.repository_url }
}

output "ecs_cluster" {
  value = aws_ecs_cluster.services.name
}

output "service_revision" {
  value = var.artifact_revision
}

output "service_desired_counts" {
  value = var.service_desired_counts
}

output "ingress_dns_name" {
  value = try(aws_lb.ingress[0].dns_name, null)
}

output "neptune_endpoint" {
  value = try("https://${aws_neptune_cluster.graph[0].endpoint}:8182", null)
}

output "neptune_import_role" {
  value = aws_iam_role.neptune_import.arn
}

output "deployment_role" {
  value = try(aws_iam_role.deployment[0].arn, null)
}

output "loader_role" {
  value = try(aws_iam_role.loader[0].arn, null)
}

output "pipeline_arn" {
  value = try(aws_sfn_state_machine.pipeline[0].arn, null)
}

output "emr_revision" {
  value = try(var.emr.revision, null)
}

output "emr_cluster_id" {
  value = try(aws_emr_cluster.pipeline[0].id, null)
}

output "pipeline_events_queue_url" {
  value = aws_sqs_queue.pipeline_events.url
}

output "pipeline_dead_letter_queue_url" {
  value = aws_sqs_queue.dead_letter.url
}

output "pipeline_operator_role" {
  value = try(aws_iam_role.pipeline_operator[0].arn, null)
}
