resource "aws_ecr_repository" "role" {
  for_each             = local.roles
  name                 = "scholarchain/${var.environment}/${each.key}"
  image_tag_mutability = "IMMUTABLE"
  force_delete         = false
  encryption_configuration {
    encryption_type = "AES256"
  }
  image_scanning_configuration {
    scan_on_push = true
  }
}

resource "aws_ecs_cluster" "services" {
  name = local.name
  setting {
    name  = "containerInsights"
    value = "disabled"
  }
}

resource "aws_cloudwatch_log_group" "service" {
  for_each          = local.roles
  name              = "/scholarchain/${var.environment}/ecs/${each.key}"
  retention_in_days = 7
}

resource "aws_efs_file_system" "snapshot" {
  encrypted        = true
  performance_mode = "generalPurpose"
  throughput_mode  = "bursting"
  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_efs_access_point" "snapshot" {
  file_system_id = aws_efs_file_system.snapshot.id
  posix_user {
    uid = 10001
    gid = 10001
  }
  root_directory {
    path = "/snapshots"
    creation_info {
      owner_uid   = 10001
      owner_gid   = 10001
      permissions = "0750"
    }
  }
}

resource "aws_efs_mount_target" "snapshot" {
  for_each        = toset(["data-0", "data-1"])
  file_system_id  = aws_efs_file_system.snapshot.id
  subnet_id       = aws_subnet.main[each.key].id
  security_groups = [aws_security_group.role["snapshot"].id]
}

resource "aws_efs_file_system_policy" "snapshot" {
  file_system_id = aws_efs_file_system.snapshot.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect    = "Deny", Principal = "*", Action = "elasticfilesystem:Client*",
        Resource  = aws_efs_file_system.snapshot.arn,
        Condition = { Bool = { "aws:SecureTransport" = "false" } }
      },
      {
        # The one-off snapshot loader role (loader.tf) mounts read-only too: ClientMount only.
        Effect    = "Allow",
        Principal = { AWS = concat([aws_iam_role.ecs["query"].arn, aws_iam_role.ecs["jobs"].arn], aws_iam_role.ecs_loader[*].arn) },
        Action    = "elasticfilesystem:ClientMount", Resource = aws_efs_file_system.snapshot.arn,
        Condition = { StringEquals = { "elasticfilesystem:AccessPointArn" = aws_efs_access_point.snapshot.arn } }
      },
      {
        Effect    = "Allow",
        Principal = { AWS = aws_iam_role.emr_node.arn },
        Action    = ["elasticfilesystem:ClientMount", "elasticfilesystem:ClientWrite"], Resource = aws_efs_file_system.snapshot.arn,
        Condition = { StringEquals = { "elasticfilesystem:AccessPointArn" = aws_efs_access_point.snapshot.arn } }
      }
    ]
  })
}

resource "aws_service_discovery_private_dns_namespace" "runtime" {
  count = var.enable_runtime ? 1 : 0
  name  = "${local.name}.internal"
  vpc   = aws_vpc.main.id
}

resource "aws_service_discovery_service" "role" {
  for_each = var.enable_runtime ? local.roles : {}
  name     = each.key
  dns_config {
    namespace_id   = aws_service_discovery_private_dns_namespace.runtime[0].id
    routing_policy = "MULTIVALUE"
    dns_records {
      ttl  = 10
      type = "A"
    }
  }
}

resource "aws_lb" "ingress" {
  count                      = var.enable_runtime ? 1 : 0
  name                       = local.name
  internal                   = true
  load_balancer_type         = "application"
  security_groups            = [aws_security_group.role["ingress"].id]
  subnets                    = local.app_subnets
  drop_invalid_header_fields = true
  enable_deletion_protection = local.protected
  desync_mitigation_mode     = "strictest"
  idle_timeout               = 30
}

resource "aws_lb_listener" "private_http" {
  count             = var.enable_runtime && var.runtime != null ? 1 : 0
  load_balancer_arn = aws_lb.ingress[0].arn
  port              = 80
  protocol          = "HTTP"
  default_action {
    type = "fixed-response"
    fixed_response {
      content_type = "application/json"
      message_body = "{\"error\":\"not_found\"}"
      status_code  = "404"
    }
  }
}

resource "aws_lb_target_group" "role" {
  for_each             = var.enable_runtime ? local.roles : {}
  name                 = "${local.name}-${each.key}"
  vpc_id               = aws_vpc.main.id
  port                 = each.value
  protocol             = "HTTP"
  target_type          = "ip"
  deregistration_delay = 30
  health_check {
    protocol            = "HTTP"
    path                = "/readyz"
    matcher             = "200"
    interval            = 20
    timeout             = 5
    healthy_threshold   = 2
    unhealthy_threshold = 3
  }
}

locals {
  # Provider selection (model-proxy contract v1). Bedrock is the default; the proxy ARNs are set
  # only when the proxy exists. EMBEDDING_REVISION stays runtime.embedding_revision, which the
  # embedding_provider validation ties to external_embedding_revision under voyage-lambda.
  model_vars = merge(
    {
      EMBEDDING_PROVIDER = var.embedding_provider
      SYNTHESIS_PROVIDER = var.synthesis_provider
      EMBEDDING_MODEL    = var.embedding_provider == "voyage-lambda" ? var.external_embedding_model : "amazon.titan-embed-text-v2:0"
      SYNTHESIS_MODEL    = var.synthesis_provider == "anthropic-lambda" ? var.external_synthesis_model : var.synthesis_model_id
    },
    !local.model_proxy_enabled ? {} : {
      EMBEDDING_FUNCTION_ARN = local.model_proxy_arns["embed"]
      SYNTHESIS_FUNCTION_ARN = local.model_proxy_arns["synthesize"]
    }
  )
  runtime_vars = var.runtime == null ? {} : merge(local.model_vars, {
    REGION              = local.region
    PROFILE             = "configured"
    BIND                = "0.0.0.0"
    STATE_TABLE         = aws_dynamodb_table.service_state.name
    DUE_INDEX           = local.due_index
    NEPTUNE_ENDPOINT    = var.enable_neptune ? "https://${aws_neptune_cluster.graph[0].endpoint}:8182" : ""
    GRAPH_RUN_ID        = var.runtime.graph_run_id
    ENTITY_RUN_ID       = var.runtime.entity_run_id
    WINDOW_START        = tostring(var.runtime.window_start)
    WINDOW_END          = tostring(var.runtime.window_end)
    SPARK_ROOT          = "/snapshots/graph"
    ENTITY_ROOT         = "/snapshots/entity"
    VECTOR_BUCKET       = aws_s3vectors_vector_bucket.semantic.vector_bucket_name
    SEMANTIC_BUCKET     = aws_s3_bucket.lake.bucket
    EMBEDDING_REVISION  = var.runtime.embedding_revision
    EMBEDDING_DIMENSION = tostring(var.embedding_dimension)
  })
}

resource "aws_ecs_task_definition" "role" {
  for_each                 = var.enable_runtime && var.runtime != null ? local.roles : {}
  family                   = "${local.name}-${each.key}"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = 512
  memory                   = 1024
  task_role_arn            = aws_iam_role.ecs[each.key].arn
  execution_role_arn       = aws_iam_role.ecs["execution"].arn
  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "X86_64"
  }
  dynamic "volume" {
    for_each = each.key == "read" ? [] : [1]
    content {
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
  }
  container_definitions = jsonencode([{
    name                   = each.key
    image                  = "${aws_ecr_repository.role[each.key].repository_url}:${var.artifact_revision}"
    command                = [each.key]
    essential              = true
    privileged             = false
    readonlyRootFilesystem = true
    stopTimeout            = 30
    linuxParameters        = { initProcessEnabled = true, capabilities = { add = [], drop = ["ALL"] } }
    systemControls         = []
    volumesFrom            = []
    portMappings           = [{ containerPort = each.value, protocol = "tcp" }]
    mountPoints = each.key == "read" ? [] : [{
      sourceVolume = "snapshot", containerPath = "/snapshots", readOnly = true
    }]
    environment = [
      for name, value in merge(local.runtime_vars, { for key, table in aws_dynamodb_table.operational : "TABLE_${key}" => table.name }) :
      { name = "SCHOLARCHAIN_SERVICE_${name}", value = value }
    ]
    secrets = [
      { name = "SCHOLARCHAIN_SERVICE_PRINCIPALS", valueFrom = aws_secretsmanager_secret.runtime["principals"].arn },
      { name = "SCHOLARCHAIN_SERVICE_CURSOR_KEY", valueFrom = aws_secretsmanager_secret.runtime["cursor-key"].arn }
    ]
    logConfiguration = {
      logDriver = "awslogs"
      options = {
        awslogs-group         = aws_cloudwatch_log_group.service[each.key].name
        awslogs-region        = local.region
        awslogs-stream-prefix = "runtime"
      }
    }
  }])
  lifecycle {
    precondition {
      condition     = var.enable_neptune && var.enable_neptune_writer && var.artifact_revision != ""
      error_message = "Runtime requires a Neptune writer, and a Git SHA; stage images and snapshots before scale-up."
    }
  }
}

resource "aws_ecs_service" "role" {
  for_each                           = var.enable_runtime && var.runtime != null ? local.roles : {}
  name                               = each.key
  cluster                            = aws_ecs_cluster.services.id
  task_definition                    = aws_ecs_task_definition.role[each.key].arn
  launch_type                        = "FARGATE"
  platform_version                   = "1.4.0"
  desired_count                      = var.service_desired_counts[each.key]
  deployment_minimum_healthy_percent = 0
  deployment_maximum_percent         = 100
  health_check_grace_period_seconds  = 90
  enable_execute_command             = false
  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }
  network_configuration {
    subnets          = local.app_subnets
    security_groups  = [aws_security_group.role[each.key].id]
    assign_public_ip = false
  }
  service_registries {
    registry_arn = aws_service_discovery_service.role[each.key].arn
  }
  load_balancer {
    target_group_arn = aws_lb_target_group.role[each.key].arn
    container_name   = each.key
    container_port   = each.value
  }
  depends_on = [aws_lb_listener_rule.api, aws_efs_mount_target.snapshot, aws_efs_file_system_policy.snapshot, aws_iam_role_policy.ecs_runtime, aws_iam_role_policy.ecs_execution, aws_vpc_endpoint.interface, aws_vpc_security_group_egress_rule.gateway, aws_vpc_security_group_ingress_rule.role, aws_vpc_security_group_egress_rule.role]
}
