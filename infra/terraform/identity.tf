locals {
  ecs_roles   = setunion(toset(keys(local.roles)), toset(["execution"]))
  secret_arns = [for secret in aws_secretsmanager_secret.runtime : secret.arn]
  neptune_data_arns = var.enable_neptune ? [
    "arn:${local.partition}:neptune-db:${local.region}:${var.account_id}:${aws_neptune_cluster.graph[0].cluster_resource_id}/*"
  ] : []
  vector_arns = [for index in aws_s3vectors_index.semantic : index.index_arn]
  prefix_arns = { for zone in local.zones : zone => "${local.bucket_arn}/${zone}/*" }
}

resource "aws_iam_role" "ecs" {
  for_each = local.ecs_roles
  name     = "${local.name}-ecs-${each.key}"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow", Principal = { Service = "ecs-tasks.amazonaws.com" }, Action = "sts:AssumeRole"
      Condition = { StringEquals = { "aws:SourceAccount" = var.account_id } }
    }]
  })
}

resource "aws_iam_role_policy" "ecs_execution" {
  name = "pull-log-and-inject"
  role = aws_iam_role.ecs["execution"].id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = concat([
      {
        Sid = "EcrAuthorization", Effect = "Allow", Action = ["ecr:GetAuthorizationToken"], Resource = "*"
      },
      {
        Sid      = "PullImages", Effect = "Allow",
        Action   = ["ecr:BatchGetImage", "ecr:GetDownloadUrlForLayer", "ecr:BatchCheckLayerAvailability"],
        Resource = [for repo in aws_ecr_repository.role : repo.arn]
      },
      {
        Sid    = "WriteContainerLogs", Effect = "Allow",
        Action = ["logs:CreateLogStream", "logs:PutLogEvents"],
        # Service log groups only: the snapshot loader has its own execution role (loader.tf).
        Resource = [for group in values(aws_cloudwatch_log_group.service) : "${group.arn}:log-stream:*"]
      }
      ], length(local.secret_arns) == 0 ? [] : [{
        Sid      = "InjectExactlyTwoRecords", Effect = "Allow", Action = ["secretsmanager:GetSecretValue"],
        Resource = local.secret_arns
    }])
  })
}

resource "aws_iam_role_policy" "ecs_runtime" {
  for_each = var.enable_runtime ? local.roles : {}
  name     = "runtime-${each.key}"
  role     = aws_iam_role.ecs[each.key].id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = concat([
      {
        Sid      = "ReadJobState", Effect = "Allow", Action = ["dynamodb:GetItem"],
        Resource = [aws_dynamodb_table.service_state.arn]
      },
      {
        Sid      = "ReadAudit", Effect = "Allow", Action = ["dynamodb:GetItem"],
        Resource = [aws_dynamodb_table.operational["QuerySession"].arn, aws_dynamodb_table.operational["EvidenceBundle"].arn]
      },
      {
        Sid       = "ReadGraph", Effect = "Allow", Action = ["neptune-db:ReadDataViaQuery"],
        Resource  = local.neptune_data_arns
        Condition = { StringEquals = { "neptune-db:QueryLanguage" = "OpenCypher" } }
      }
      ], [for statement in [
        {
          Sid      = "WriteJobState", Effect = "Allow", Action = ["dynamodb:PutItem"],
          Resource = [aws_dynamodb_table.service_state.arn]
        },
        {
          Sid      = "WriteAudit", Effect = "Allow", Action = ["dynamodb:PutItem"],
          Resource = [aws_dynamodb_table.operational["QuerySession"].arn, aws_dynamodb_table.operational["EvidenceBundle"].arn]
        },
        {
          Sid      = "ReadSemanticText", Effect = "Allow", Action = ["s3:GetObject"],
          Resource = [local.prefix_arns["semantic-context"]]
        },
        {
          Sid      = "SearchVectorIndexes", Effect = "Allow", Action = ["s3vectors:QueryVectors", "s3vectors:GetVectors"],
          Resource = local.vector_arns
        },
        {
          Sid = "InvokeApprovedModels", Effect = "Allow", Action = ["bedrock:InvokeModel"],
          Resource = [
            "arn:${local.partition}:bedrock:${local.region}::foundation-model/amazon.titan-embed-text-v2:0",
            "arn:${local.partition}:bedrock:${local.region}::foundation-model/${var.synthesis_model_id}"
          ]
        },
        {
          Sid       = "ReadOnlySnapshotMount", Effect = "Allow", Action = ["elasticfilesystem:ClientMount"],
          Resource  = aws_efs_file_system.snapshot.arn,
          Condition = { StringEquals = { "elasticfilesystem:AccessPointArn" = aws_efs_access_point.snapshot.arn } }
        }
        ] : statement if each.key != "read"], each.key != "jobs" ? [] : [{
        Sid      = "PollDueJobs", Effect = "Allow", Action = ["dynamodb:Query"],
        Resource = ["${aws_dynamodb_table.service_state.arn}/index/${local.due_index}"]
        }], !contains(["query", "jobs"], each.key) || !local.model_proxy_enabled ? [] : [{
        # Model-proxy contract v1.1: the query and jobs roles invoke embed and synthesize, exact
        # unqualified ARNs only. The read role and the execution roles get no lambda action.
        Sid      = "InvokeModelProxies", Effect = "Allow", Action = ["lambda:InvokeFunction"],
        Resource = [local.model_proxy_arns["embed"], local.model_proxy_arns["synthesize"]]
    }])
  })
}

resource "aws_iam_role" "neptune_import" {
  name = "${local.name}-neptune-import"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow", Principal = { Service = "rds.amazonaws.com" }, Action = "sts:AssumeRole"
      Condition = { StringEquals = { "aws:SourceAccount" = var.account_id } }
    }]
  })
}

resource "aws_iam_role_policy" "neptune_import" {
  name = "read-graph-objects"
  role = aws_iam_role.neptune_import.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect = "Allow", Action = ["s3:GetObject"], Resource = [local.prefix_arns["graph"]]
      },
      {
        Effect    = "Allow", Action = ["s3:ListBucket"], Resource = [local.bucket_arn],
        Condition = { StringLike = { "s3:prefix" = ["graph/*"] } }
      },
      { Effect = "Allow", Action = ["s3:GetBucketLocation"], Resource = [local.bucket_arn] }
    ]
  })
}

resource "aws_iam_role" "loader" {
  count = var.loader_operator_arn != null ? 1 : 0
  name  = "${local.name}-data-loader"
  assume_role_policy = jsonencode({
    Version   = "2012-10-17"
    Statement = [{ Effect = "Allow", Action = "sts:AssumeRole", Principal = { AWS = var.loader_operator_arn } }]
  })
  lifecycle {
    precondition {
      condition     = startswith(var.loader_operator_arn, "arn:aws:iam::${var.account_id}:role/")
      error_message = "The operator role must belong to the designated account."
    }
  }
}

resource "aws_iam_role_policy" "loader" {
  count = var.loader_operator_arn != null ? 1 : 0
  name  = "load-data"
  role  = aws_iam_role.loader[0].id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = concat([
      {
        Effect   = "Allow", Action = ["dynamodb:GetItem", "dynamodb:PutItem"],
        Resource = [for key in ["RunLedger", "EntityLinkCache", "ArtifactRegistry"] : aws_dynamodb_table.operational[key].arn]
      },
      {
        Effect   = "Allow", Action = ["s3:PutObject", "s3:GetObject"],
        Resource = [for zone in ["curated", "graph", "semantic-context", "rag", "reports"] : local.prefix_arns[zone]]
      },
      {
        Effect = "Allow", Action = ["s3vectors:GetIndex", "s3vectors:PutVectors", "s3vectors:GetVectors"], Resource = local.vector_arns
      },
      {
        Effect   = "Allow", Action = ["bedrock:InvokeModel"],
        Resource = ["arn:${local.partition}:bedrock:${local.region}::foundation-model/amazon.titan-embed-text-v2:0"]
      }
      ], !var.enable_neptune ? [] : [{
        Effect   = "Allow", Action = ["neptune-db:ReadDataViaQuery", "neptune-db:WriteDataViaQuery", "neptune-db:StartLoaderJob", "neptune-db:GetLoaderJobStatus"],
        Resource = local.neptune_data_arns
      }],
      !var.enable_runtime ? [] : [{
        Effect    = "Allow", Action = ["elasticfilesystem:ClientMount", "elasticfilesystem:ClientWrite"],
        Resource  = aws_efs_file_system.snapshot.arn,
        Condition = { StringEquals = { "elasticfilesystem:AccessPointArn" = aws_efs_access_point.snapshot.arn } }
    }])
  })
}

resource "aws_iam_role" "deployment" {
  count = var.deployment_operator_arn != null ? 1 : 0
  name  = "${local.name}-deployment"
  assume_role_policy = jsonencode({
    Version   = "2012-10-17"
    Statement = [{ Effect = "Allow", Action = "sts:AssumeRole", Principal = { AWS = var.deployment_operator_arn } }]
  })
  lifecycle {
    precondition {
      condition     = startswith(var.deployment_operator_arn, "arn:aws:iam::${var.account_id}:role/")
      error_message = "The deployment operator role must belong to the designated account."
    }
  }
}

resource "aws_iam_role_policy" "deployment" {
  count = var.deployment_operator_arn != null ? 1 : 0
  name  = "publish-and-verify"
  role  = aws_iam_role.deployment[0].id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      { Effect = "Allow", Action = ["ecr:GetAuthorizationToken"], Resource = "*" },
      {
        Effect = "Allow",
        Action = [
          "ecr:BatchCheckLayerAvailability", "ecr:InitiateLayerUpload", "ecr:UploadLayerPart", "ecr:CompleteLayerUpload",
          "ecr:PutImage", "ecr:DescribeImages", "ecr:DescribeImageScanFindings", "ecr:BatchGetImage"
        ],
        Resource = [for repo in aws_ecr_repository.role : repo.arn]
      },
      {
        Effect   = "Allow", Action = ["ecs:DescribeServices"],
        Resource = [for role in keys(local.roles) : "arn:${local.partition}:ecs:${local.region}:${var.account_id}:service/${local.name}/${role}"]
      },
      {
        # This AWS API does not support scoped task-definition ARNs in IAM.
        Effect    = "Allow", Action = ["ecs:DescribeTaskDefinition"], Resource = "*",
        Condition = { StringEquals = { "aws:RequestedRegion" = local.region } }
      }
    ]
  })
}
