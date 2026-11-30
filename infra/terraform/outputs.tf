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

output "ingress_base_url" {
  description = "Public HTTPS stage URL. Application routes begin with /v1 on the stage host."
  value       = try(aws_api_gateway_stage.api[0].invoke_url, null)
}

output "runtime_secret_arns" {
  description = "Populate these records outside Terraform before starting service tasks."
  value       = { for name, secret in aws_secretsmanager_secret.runtime : name => secret.arn }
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

output "loader" {
  description = "Run-task inputs for the one-off snapshot loader (scripts/run-bounded-pipeline.sh --stage load), or null when it is not enabled."
  value = length(aws_ecs_task_definition.loader) == 0 ? null : {
    task_definition_arn     = aws_ecs_task_definition.loader[0].arn
    family                  = aws_ecs_task_definition.loader[0].family
    cluster                 = aws_ecs_cluster.services.name
    subnets                 = local.app_subnets
    security_group          = aws_security_group.role["jobs"].id
    log_group               = aws_cloudwatch_log_group.loader[0].name
    log_stream_prefix       = "${local.loader_stream_prefix}/${local.loader_container}"
    container               = local.loader_container
    image                   = "${aws_ecr_repository.role["jobs"].repository_url}:${var.artifact_revision}"
    task_role               = aws_iam_role.ecs_loader[0].arn
    execution_role          = aws_iam_role.ecs_loader_execution[0].arn
    neptune_import_role     = aws_iam_role.neptune_import.arn
    neptune_target          = "${aws_neptune_cluster.graph[0].endpoint}:8182"
    artifact_registry_table = aws_dynamodb_table.operational["ArtifactRegistry"].name
    vector_bucket           = aws_s3vectors_vector_bucket.semantic.vector_bucket_name
    vector_indexes          = sort(keys(aws_s3vectors_index.semantic))
  }
}

output "model_proxy" {
  description = "Model-proxy function ARNs, secret names (values are set out of band) and selected providers, or null when the proxy is disabled."
  value = !local.model_proxy_enabled ? null : {
    functions          = { for key, fn in aws_lambda_function.model_proxy : key => fn.arn }
    secrets            = { for key, secret in aws_secretsmanager_secret.model : key => secret.name }
    lambda_endpoint    = local.model_proxy_endpoint_enabled
    embedding_provider = var.embedding_provider
    synthesis_provider = var.synthesis_provider
  }
}
