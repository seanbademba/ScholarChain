# One-off snapshot loader (Phase 14): a run-task-only ECS task definition that runs the jobs image
# with the single argument `load` (modules/services README, "Snapshot loader"). It loads one
# completed Spark graph run from the read-only snapshot mount into Neptune (bulk load through the
# cluster's associated import role) and then into S3 Vectors (Titan V2 embeddings).
#
# There is deliberately no ECS service, no schedule and no EventBridge target: the task starts only
# when the approved operator script (scripts/run-bounded-pipeline.sh --stage load) calls
# ecs run-task once, after its approval, clean-tree, account and spend gates.
#
# Network: the task reuses the private app subnets and the existing `jobs` security group, which
# already reaches Neptune (8182), the snapshot mount targets (2049), the runtime endpoints (ECR,
# CloudWatch Logs; 443), the model endpoints (Bedrock Runtime, S3 Vectors; 443) and the S3 and
# DynamoDB gateways (443). With the model proxy enabled, the jobs group also reaches the Lambda
# interface endpoint (network.tf); the loader task role may invoke only the embed function.
#
# Gated on the existing flags only: it exists when the runtime, Neptune and the runtime snapshot
# settings (var.runtime) are all present, and it carries the same Neptune-writer and Git SHA
# precondition as the service task definitions.

locals {
  loader_enabled = var.enable_runtime && var.enable_neptune && var.runtime != null
  # Values shared with the query and jobs roles are taken from local.runtime_vars, so the loader
  # writes exactly the run, window, bucket and embedding settings that the runtime serves.
  loader_shared_vars = [
    "REGION", "PROFILE", "GRAPH_RUN_ID", "ENTITY_RUN_ID", "WINDOW_START", "WINDOW_END", "SPARK_ROOT", "ENTITY_ROOT",
    "NEPTUNE_ENDPOINT", "SEMANTIC_BUCKET", "VECTOR_BUCKET", "EMBEDDING_MODEL", "EMBEDDING_REVISION", "EMBEDDING_DIMENSION",
    "EMBEDDING_PROVIDER"
  ]
  # The loader embeds only, so it gets the embed ARN and never the synthesis one.
  loader_model_vars = !local.model_proxy_enabled ? {} : { EMBEDDING_FUNCTION_ARN = local.model_proxy_arns["embed"] }
  loader_vars = !local.loader_enabled ? {} : merge(
    { for name in local.loader_shared_vars : name => local.runtime_vars[name] },
    local.loader_model_vars,
    { for key, table in aws_dynamodb_table.operational : "TABLE_${key}" => table.name },
    {
      GRAPH_BUCKET          = aws_s3_bucket.lake.bucket
      NEPTUNE_LOAD_ROLE_ARN = aws_iam_role.neptune_import.arn
      LOAD_STEPS            = "graph,vectors"
      # Bounded, plan-reviewed cost drivers: the document and vector cap (default 10,000; the
      # loader's own Titan V2 call cap defaults to this plus 10%) and the overall deadline
      # (default 45 minutes) that the operator script's wait is derived from.
      LOAD_MAX_VECTORS = tostring(var.loader_max_vectors)
      LOAD_DEADLINE_MS = tostring(var.loader_deadline_ms)
      CODE_REVISION    = var.artifact_revision
    }
  )
  # Object access is limited to the one configured graph run (README: graph/v1/<run>/ and
  # semantic-context/v1/<run>/).
  loader_object_arns = !local.loader_enabled ? [] : [
    "${local.bucket_arn}/graph/v1/${var.runtime.graph_run_id}/*",
    "${local.bucket_arn}/semantic-context/v1/${var.runtime.graph_run_id}/*"
  ]
  loader_list_prefixes = !local.loader_enabled ? [] : ["semantic-context/v1/${var.runtime.graph_run_id}/*"]
  loader_container     = "loader"
  loader_stream_prefix = "loader"
}

resource "aws_cloudwatch_log_group" "loader" {
  count             = local.loader_enabled ? 1 : 0
  name              = "/scholarchain/${var.environment}/ecs/loader"
  retention_in_days = 7
}

resource "aws_iam_role" "ecs_loader" {
  count       = local.loader_enabled ? 1 : 0
  name        = "${local.name}-ecs-loader"
  description = "Task role of the one-off snapshot loader (run-task only)."
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow", Principal = { Service = "ecs-tasks.amazonaws.com" }, Action = "sts:AssumeRole"
      Condition = { StringEquals = { "aws:SourceAccount" = var.account_id } }
    }]
  })
}

# No iam:PassRole: StartLoaderJob is authorized by neptune-db:StartLoaderJob on the database
# resource alone (Neptune user guide, "IAM actions for data access"); iam:PassRole is documented
# only for associating the import role with the cluster, which Terraform does (iam_roles).
resource "aws_iam_role_policy" "ecs_loader" {
  count = local.loader_enabled ? 1 : 0
  name  = "load-one-snapshot"
  role  = aws_iam_role.ecs_loader[0].id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = concat([
      {
        Sid      = "StageRunObjects", Effect = "Allow", Action = ["s3:PutObject", "s3:GetObject"],
        Resource = local.loader_object_arns
      },
      {
        # Lets a missing vector checkpoint read as 404 instead of 403 (README, "AWS access").
        Sid       = "ListRunSemanticPrefix", Effect = "Allow", Action = ["s3:ListBucket"], Resource = [local.bucket_arn],
        Condition = { StringLike = { "s3:prefix" = local.loader_list_prefixes } }
      },
      {
        Sid      = "RunLedgerAndRegistry", Effect = "Allow", Action = ["dynamodb:GetItem", "dynamodb:PutItem"],
        Resource = [aws_dynamodb_table.operational["RunLedger"].arn, aws_dynamodb_table.operational["ArtifactRegistry"].arn]
      },
      {
        Sid      = "NeptuneBulkLoad", Effect = "Allow", Action = ["neptune-db:StartLoaderJob", "neptune-db:GetLoaderJobStatus"],
        Resource = local.neptune_data_arns
      },
      {
        Sid = "PutVectors", Effect = "Allow", Action = ["s3vectors:PutVectors"], Resource = local.vector_arns
      },
      {
        Sid      = "EmbedTitanV2", Effect = "Allow", Action = ["bedrock:InvokeModel"],
        Resource = ["arn:${local.partition}:bedrock:${local.region}::foundation-model/amazon.titan-embed-text-v2:0"]
      },
      {
        Sid       = "ReadOnlySnapshotMount", Effect = "Allow", Action = ["elasticfilesystem:ClientMount"],
        Resource  = aws_efs_file_system.snapshot.arn,
        Condition = { StringEquals = { "elasticfilesystem:AccessPointArn" = aws_efs_access_point.snapshot.arn } }
      }
      ], !local.model_proxy_enabled ? [] : [{
        # Model-proxy contract v1: the loader invokes the embed proxy only, by exact ARN.
        Sid = "InvokeEmbeddingProxy", Effect = "Allow", Action = ["lambda:InvokeFunction"], Resource = [local.model_proxy_arns["embed"]]
    }])
  })
}

# Dedicated loader execution role (review finding A1). The shared `execution` role can read the
# runtime secrets; the operator may pass the loader's roles to ECS, so a run-task override could
# otherwise place that role in the task-role slot. This role pulls the jobs image and writes the
# loader log group, and has no Secrets Manager access at all (the loader has no `secrets`).
resource "aws_iam_role" "ecs_loader_execution" {
  count       = local.loader_enabled ? 1 : 0
  name        = "${local.name}-ecs-loader-execution"
  description = "Execution role of the one-off snapshot loader: jobs image pull and loader logs only; no secrets."
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow", Principal = { Service = "ecs-tasks.amazonaws.com" }, Action = "sts:AssumeRole"
      Condition = { StringEquals = { "aws:SourceAccount" = var.account_id } }
    }]
  })
}

resource "aws_iam_role_policy" "ecs_loader_execution" {
  count = local.loader_enabled ? 1 : 0
  name  = "pull-jobs-image-and-log"
  role  = aws_iam_role.ecs_loader_execution[0].id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        # GetAuthorizationToken has no resource-level permissions.
        Sid = "EcrAuthorization", Effect = "Allow", Action = ["ecr:GetAuthorizationToken"], Resource = "*"
      },
      {
        Sid      = "PullJobsImage", Effect = "Allow",
        Action   = ["ecr:BatchGetImage", "ecr:GetDownloadUrlForLayer", "ecr:BatchCheckLayerAvailability"],
        Resource = [aws_ecr_repository.role["jobs"].arn]
      },
      {
        Sid      = "WriteLoaderLogs", Effect = "Allow", Action = ["logs:CreateLogStream", "logs:PutLogEvents"],
        Resource = ["${aws_cloudwatch_log_group.loader[0].arn}:log-stream:*"]
      }
    ]
  })
}

resource "aws_ecs_task_definition" "loader" {
  count                    = local.loader_enabled ? 1 : 0
  family                   = "${local.name}-loader"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  # 0.5 vCPU / 2 GiB, a valid Fargate pair (512 CPU takes 1-4 GB). With the image's
  # MaxRAMPercentage=75 the heap is 1536 MiB. Measured on the enriched snapshot (11,832 vectors):
  # a 512 MiB heap ran out of memory, 768 MiB (the old 1024 MiB task) peaked at 741 MiB with no
  # margin, and 1536 MiB completed a load plus a rerun at a 1,177 MiB peak.
  cpu                = 512
  memory             = 2048
  task_role_arn      = aws_iam_role.ecs_loader[0].arn
  execution_role_arn = aws_iam_role.ecs_loader_execution[0].arn
  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "X86_64"
  }
  volume {
    name = "snapshot"
    efs_volume_configuration {
      file_system_id     = aws_efs_file_system.snapshot.id
      transit_encryption = "ENABLED"
      authorization_config {
        access_point_id = aws_efs_access_point.snapshot.id
        iam             = "ENABLED"
      }
    }
  }
  container_definitions = jsonencode([{
    name                   = local.loader_container
    image                  = "${aws_ecr_repository.role["jobs"].repository_url}:${var.artifact_revision}"
    command                = ["load"]
    essential              = true
    privileged             = false
    readonlyRootFilesystem = true
    stopTimeout            = 30
    linuxParameters        = { initProcessEnabled = true, capabilities = { add = [], drop = ["ALL"] } }
    systemControls         = []
    volumesFrom            = []
    portMappings           = []
    mountPoints            = [{ sourceVolume = "snapshot", containerPath = "/snapshots", readOnly = true }]
    environment = [
      for name, value in local.loader_vars : { name = "SCHOLARCHAIN_SERVICE_${name}", value = value }
    ]
    logConfiguration = {
      logDriver = "awslogs"
      options = {
        awslogs-group         = aws_cloudwatch_log_group.loader[0].name
        awslogs-region        = local.region
        awslogs-stream-prefix = local.loader_stream_prefix
      }
    }
  }])
  lifecycle {
    precondition {
      condition     = var.enable_neptune_writer && var.artifact_revision != ""
      error_message = "The snapshot loader requires a Neptune writer and a Git SHA image revision."
    }
  }
}
