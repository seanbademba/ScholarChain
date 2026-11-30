# Neptune bulk-load diagnostic (Phase 14 recovery): a run-task-only ECS task definition that reads
# the status of ONE Neptune bulk-load job (GET /loader/<id>?details=true&errors=true) and prints the
# response body. It reuses the loader's existing task role (which already holds
# neptune-db:GetLoaderJobStatus), execution role, jobs image and log group: no IAM change, no new
# image, no service and no desired count. It never starts, cancels or lists load jobs and never
# runs a query. A human approves each run-task; the caller passes private subnets, the loader
# security group and assignPublicIp=DISABLED.
#
# Credentials are read from the ECS container-credentials endpoint and passed to curl's SigV4
# signer; they are never echoed (no xtrace) and only the response body reaches the log.

locals {
  neptune_diag_default_load_id = "a687afa1-9ff7-47f5-9b8f-d96660098564"
  # The whole script re-executes itself once under `timeout 120`, so every step, including the
  # credential fetch, is bounded. The exit status is curl's (or 124 on timeout).
  neptune_diag_script = <<-EOT
    if [ "$SCHOLARCHAIN_DIAG_BOUNDED" != "1" ]; then
      export SCHOLARCHAIN_DIAG_BOUNDED=1
      exec timeout 120 bash -c "$BASH_EXECUTION_STRING"
    fi
    set +x
    set -euo pipefail
    [[ "$LOAD_ID" =~ ^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$ ]] || { echo "diag: invalid LOAD_ID" >&2; exit 64; }
    [[ "$NEPTUNE_TARGET" =~ ^[A-Za-z0-9.-]+:[0-9]+$ ]] || { echo "diag: invalid NEPTUNE_TARGET" >&2; exit 64; }
    creds=$(curl -sS --fail --max-time 10 "http://169.254.170.2$AWS_CONTAINER_CREDENTIALS_RELATIVE_URI")
    field() { printf '%s' "$creds" | sed -n "s/.*\"$1\" *: *\"\([^\"]*\)\".*/\1/p"; }
    AK=$(field AccessKeyId)
    SK=$(field SecretAccessKey)
    TOKEN=$(field Token)
    unset creds
    [ -n "$AK" ] && [ -n "$SK" ] && [ -n "$TOKEN" ] || { echo "diag: container credentials unavailable" >&2; exit 65; }
    rc=0
    curl -sS --max-time 60 --aws-sigv4 'aws:amz:us-east-1:neptune-db' --user "$AK:$SK" -H "x-amz-security-token: $TOKEN" "https://$NEPTUNE_TARGET/loader/$LOAD_ID?details=true&errors=true&page=1&errorsPerPage=50" || rc=$?
    echo
    exit "$rc"
  EOT
}

resource "aws_ecs_task_definition" "neptune_diag" {
  count                    = local.loader_enabled ? 1 : 0
  family                   = "${local.name}-neptune-diag"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = 256
  memory                   = 512
  task_role_arn            = aws_iam_role.ecs_loader[0].arn
  execution_role_arn       = aws_iam_role.ecs_loader_execution[0].arn
  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "X86_64"
  }
  container_definitions = jsonencode([{
    name                   = "neptune-diag"
    image                  = "${aws_ecr_repository.role["jobs"].repository_url}:${var.artifact_revision}"
    entryPoint             = ["bash", "-c"]
    command                = [local.neptune_diag_script]
    essential              = true
    privileged             = false
    readonlyRootFilesystem = true
    stopTimeout            = 10
    linuxParameters        = { initProcessEnabled = true, capabilities = { add = [], drop = ["ALL"] } }
    systemControls         = []
    volumesFrom            = []
    portMappings           = []
    environment = [
      { name = "LOAD_ID", value = local.neptune_diag_default_load_id },
      { name = "NEPTUNE_TARGET", value = trimprefix(local.runtime_vars["NEPTUNE_ENDPOINT"], "https://") }
    ]
    logConfiguration = {
      logDriver = "awslogs"
      options = {
        awslogs-group         = aws_cloudwatch_log_group.loader[0].name
        awslogs-region        = local.region
        awslogs-stream-prefix = "diag"
      }
    }
  }])
  lifecycle {
    precondition {
      condition     = var.artifact_revision != "" && local.region == "us-east-1"
      error_message = "The Neptune diagnostic needs a Git SHA image revision and us-east-1 (its SigV4 scope is fixed)."
    }
  }
}
