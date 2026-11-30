mock_provider "aws" {
  mock_data "aws_partition" {
    defaults = { partition = "aws" }
  }
}

override_resource {
  target          = aws_kms_key.pipeline
  override_during = plan
  values          = { arn = "arn:aws:kms:us-east-1:000000000001:key/11111111-1111-1111-1111-111111111111" }
}

override_resource {
  target          = aws_kms_key.vector_audit
  override_during = plan
  values          = { arn = "arn:aws:kms:us-east-1:000000000001:key/22222222-2222-2222-2222-222222222222" }
}

override_resource {
  target          = aws_lb.ingress[0]
  override_during = plan
  values = {
    arn      = "arn:aws:elasticloadbalancing:us-east-1:000000000001:loadbalancer/app/mock/aaaaaaaaaaaaaaaa"
    dns_name = "mock.internal.example"
  }
}

override_resource {
  target          = aws_apigatewayv2_vpc_link.rest[0]
  override_during = plan
  values          = { id = "abcdefgh" }
}

variables {
  account_id = "000000000001"
}

run "bounded_default" {
  command = plan

  assert {
    condition     = length(aws_subnet.main) == 4 && length(aws_vpc_endpoint.interface) == 0 && alltrue([for subnet in aws_subnet.main : !subnet.map_public_ip_on_launch])
    error_message = "Default foundation must have private address assignment and no paid interface endpoints."
  }

  assert {
    condition     = length(aws_emr_cluster.pipeline) == 0 && length(aws_neptune_cluster.graph) == 0 && length(aws_ecs_service.role) == 0 && length(aws_lb.ingress) == 0 && length(aws_api_gateway_stage.api) == 0
    error_message = "Default plan must exclude billable application compute, Neptune, EMR and ingress."
  }

  assert {
    condition     = length(aws_s3vectors_index.semantic) == 5 && length(aws_dynamodb_table.operational) == 5 && aws_dynamodb_table.service_state.hash_key == "id"
    error_message = "Preserve the five vector indexes, five operational tables and Phase 10 state key."
  }

  assert {
    condition     = aws_s3_bucket_public_access_block.lake.block_public_policy && aws_s3_bucket_public_access_block.lake.block_public_acls && aws_s3_bucket_public_access_block.lake.restrict_public_buckets && aws_efs_file_system.snapshot.encrypted
    error_message = "Default storage must block public S3 access and encrypt shared snapshots."
  }

  assert {
    condition     = length(aws_ecs_task_definition.loader) == 0 && length(aws_iam_role.ecs_loader) == 0 && length(aws_cloudwatch_log_group.loader) == 0
    error_message = "The snapshot loader must not exist unless the runtime and Neptune are enabled."
  }
}

run "enabled_course" {
  command = plan

  variables {
    enable_runtime         = true
    enable_neptune         = true
    enable_emr             = true
    service_desired_counts = { query = 1, jobs = 0, read = 1 }
    artifact_revision      = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    runtime = {
      inbound_cidrs      = ["192.0.2.1/32"]
      graph_run_id       = "run:v1:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
      entity_run_id      = "run:v1:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
      window_start       = 2020
      window_end         = 2024
      embedding_revision = "mock-revision"
    }
    emr = {
      revision     = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
      spark_sha512 = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    }
  }

  assert {
    condition = toset(keys(aws_ecs_service.role)) == toset(["query", "jobs", "read"]) && alltrue([
      for role, service in aws_ecs_service.role : service.desired_count == var.service_desired_counts[role] &&
      !one(service.network_configuration).assign_public_ip &&
      service.deployment_maximum_percent == 100
    ])
    error_message = "Runtime roles must be independently deployed with private interfaces and bounded capacity."
  }

  assert {
    condition     = length(aws_vpc_endpoint.interface) == 7 && aws_neptune_cluster.graph[0].storage_encrypted && !aws_neptune_cluster_instance.graph[0].publicly_accessible && aws_neptune_cluster.graph[0].iam_database_authentication_enabled
    error_message = "The enabled course plan must use private AWS endpoints and private encrypted Neptune with IAM auth."
  }

  assert {
    condition = (
      aws_lb.ingress[0].internal && aws_lb_listener.private_http[0].protocol == "HTTP" &&
      aws_vpc_security_group_ingress_rule.role["gateway-link-ingress"].from_port == 80 &&
      aws_api_gateway_rest_api.api[0].security_policy == "SecurityPolicy_TLS13_1_2_2021_06" &&
      aws_api_gateway_stage.api[0].stage_name == "v1" &&
      toset(keys(aws_secretsmanager_secret.runtime)) == toset(["principals", "cursor-key"])
    )
    error_message = "Expose only the CIDR-restricted v1 HTTPS API and use VPC Link HTTP to the private ALB and managed secret records."
  }

  assert {
    condition = (
      toset(jsondecode(aws_api_gateway_rest_api.api[0].body)["x-amazon-apigateway-policy"].Statement[0].Condition.NotIpAddress["aws:SourceIp"]) == var.runtime.inbound_cidrs &&
      length(jsondecode(aws_api_gateway_rest_api.api[0].body).paths) == 10 &&
      jsondecode(aws_api_gateway_rest_api.api[0].body).paths["/query"].post["x-amazon-apigateway-integration"].type == "http_proxy" &&
      one(one(one(aws_lb_listener_rule.api["job"].transform).url_rewrite_config).rewrite).replace == "/v1/$2" &&
      one(one(one(aws_lb_listener_rule.api["health"].transform).url_rewrite_config).rewrite).replace == "/$2" &&
      !one(aws_api_gateway_method_settings.api[0].settings).data_trace_enabled
    )
    error_message = "Only the selected methods and routes should be proxied with normalized paths and no payload tracing."
  }

  assert {
    condition     = aws_cloudtrail.vectors[0].kms_key_id == aws_kms_key.vector_audit.arn && aws_kms_key.pipeline.description != aws_kms_key.vector_audit.description
    error_message = "CloudTrail audit logs must use the dedicated customer-managed key."
  }

  assert {
    condition     = aws_sqs_queue.pipeline_events.kms_master_key_id == aws_kms_key.pipeline.arn && aws_sqs_queue.dead_letter.kms_master_key_id == aws_kms_key.pipeline.arn
    error_message = "EventBridge target and DLQ must use the explicit customer-managed key."
  }

  assert {
    condition = (one(aws_emr_cluster.pipeline[0].auto_termination_policy).idle_timeout == 1800 &&
      one(aws_emr_managed_scaling_policy.pipeline[0].compute_limits).maximum_capacity_units == 3 &&
    length(aws_sfn_state_machine.pipeline) == 1 && !one(aws_sfn_state_machine.pipeline[0].logging_configuration).include_execution_data)
    error_message = "EMR must use bounded scaling and idle termination, and the workflow must protect payloads."
  }
}

run "retained_course_graph" {
  command = plan

  variables {
    enable_neptune        = true
    enable_neptune_writer = false
  }

  assert {
    condition     = length(aws_neptune_cluster.graph) == 1 && length(aws_neptune_cluster_instance.graph) == 0 && length(aws_vpc_endpoint.interface) == 0
    error_message = "Course quiesce retains Neptune data without a writer or billable interface endpoints."
  }

  assert {
    condition     = length(aws_ecs_task_definition.loader) == 0 && length(aws_iam_role_policy.ecs_loader) == 0
    error_message = "Without the runtime the snapshot loader is not created."
  }
}

# Phase 14 one-off snapshot loader: run-task only, jobs image, read-only snapshot mount, no
# secrets, and a task role limited to the actions in the services README "Snapshot loader" table.
run "enabled_loader" {
  command = plan

  variables {
    enable_runtime    = true
    enable_neptune    = true
    artifact_revision = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    runtime = {
      inbound_cidrs      = ["192.0.2.1/32"]
      graph_run_id       = "run:v1:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
      entity_run_id      = "run:v1:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
      window_start       = 2020
      window_end         = 2024
      embedding_revision = "mock-revision"
    }
  }

  override_resource {
    target          = aws_ecr_repository.role
    override_during = plan
    values = {
      arn            = "arn:aws:ecr:us-east-1:000000000001:repository/scholarchain/course/jobs"
      repository_url = "000000000001.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/jobs"
    }
  }
  override_resource {
    target          = aws_neptune_cluster.graph
    override_during = plan
    values = {
      endpoint            = "graph.cluster-mock.us-east-1.neptune.amazonaws.com"
      cluster_resource_id = "cluster-MOCKRESOURCEID"
    }
  }
  override_resource {
    target          = aws_iam_role.neptune_import
    override_during = plan
    values          = { arn = "arn:aws:iam::000000000001:role/scholarchain-course-neptune-import" }
  }
  override_resource {
    target          = aws_iam_role.ecs_loader
    override_during = plan
    values          = { arn = "arn:aws:iam::000000000001:role/scholarchain-course-ecs-loader" }
  }
  override_resource {
    target          = aws_iam_role.ecs
    override_during = plan
    values          = { arn = "arn:aws:iam::000000000001:role/scholarchain-course-ecs-role" }
  }
  override_resource {
    target          = aws_iam_role.emr_node
    override_during = plan
    values          = { arn = "arn:aws:iam::000000000001:role/scholarchain-course-emr-node" }
  }
  override_resource {
    target          = aws_dynamodb_table.operational
    override_during = plan
    values          = { arn = "arn:aws:dynamodb:us-east-1:000000000001:table/mock" }
  }
  override_resource {
    target          = aws_s3vectors_index.semantic
    override_during = plan
    values          = { index_arn = "arn:aws:s3vectors:us-east-1:000000000001:bucket/mock/index/mock" }
  }
  override_resource {
    target          = aws_efs_file_system.snapshot
    override_during = plan
    values          = { arn = "arn:aws:elasticfilesystem:us-east-1:000000000001:file-system/fs-mock" }
  }
  override_resource {
    target          = aws_efs_access_point.snapshot
    override_during = plan
    values          = { arn = "arn:aws:elasticfilesystem:us-east-1:000000000001:access-point/fsap-mock" }
  }
  override_resource {
    target          = aws_cloudwatch_log_group.loader
    override_during = plan
    values          = { arn = "arn:aws:logs:us-east-1:000000000001:log-group:/scholarchain/course/ecs/loader" }
  }
  override_resource {
    target          = aws_cloudwatch_log_group.service
    override_during = plan
    values          = { arn = "arn:aws:logs:us-east-1:000000000001:log-group:/scholarchain/course/ecs/role" }
  }
  override_resource {
    target          = aws_secretsmanager_secret.runtime
    override_during = plan
    values          = { arn = "arn:aws:secretsmanager:us-east-1:000000000001:secret:mock" }
  }

  assert {
    condition = (
      length(aws_ecs_task_definition.loader) == 1 &&
      aws_ecs_task_definition.loader[0].family == "scholarchain-course-loader" &&
      aws_ecs_task_definition.loader[0].cpu == "512" && aws_ecs_task_definition.loader[0].memory == "2048" &&
      one(aws_ecs_task_definition.loader[0].runtime_platform).cpu_architecture == "X86_64" &&
      toset(aws_ecs_task_definition.loader[0].requires_compatibilities) == toset(["FARGATE"]) &&
      toset(keys(aws_ecs_service.role)) == toset(["query", "jobs", "read"])
    )
    error_message = "The loader is one bounded Fargate x86 task definition with no ECS service of its own."
  }

  assert {
    condition = (
      jsondecode(aws_ecs_task_definition.loader[0].container_definitions)[0].command == ["load"] &&
      jsondecode(aws_ecs_task_definition.loader[0].container_definitions)[0].image == "000000000001.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/jobs:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" &&
      !contains(keys(jsondecode(aws_ecs_task_definition.loader[0].container_definitions)[0]), "secrets") &&
      length(jsondecode(aws_ecs_task_definition.loader[0].container_definitions)[0].portMappings) == 0 &&
      jsondecode(aws_ecs_task_definition.loader[0].container_definitions)[0].readonlyRootFilesystem &&
      jsondecode(aws_ecs_task_definition.loader[0].container_definitions)[0].mountPoints == [{ sourceVolume = "snapshot", containerPath = "/snapshots", readOnly = true }] &&
      jsondecode(aws_ecs_task_definition.loader[0].container_definitions)[0].logConfiguration.options["awslogs-group"] == "/scholarchain/course/ecs/loader" &&
      aws_cloudwatch_log_group.loader[0].retention_in_days == 7
    )
    error_message = "The loader runs the immutable jobs image with `load`, a read-only snapshot mount, its own log group and no secrets."
  }

  assert {
    condition = (
      { for e in jsondecode(aws_ecs_task_definition.loader[0].container_definitions)[0].environment : e.name => e.value } == {
        SCHOLARCHAIN_SERVICE_REGION                 = "us-east-1"
        SCHOLARCHAIN_SERVICE_PROFILE                = "configured"
        SCHOLARCHAIN_SERVICE_GRAPH_RUN_ID           = var.runtime.graph_run_id
        SCHOLARCHAIN_SERVICE_ENTITY_RUN_ID          = var.runtime.entity_run_id
        SCHOLARCHAIN_SERVICE_WINDOW_START           = "2020"
        SCHOLARCHAIN_SERVICE_WINDOW_END             = "2024"
        SCHOLARCHAIN_SERVICE_SPARK_ROOT             = "/snapshots/graph"
        SCHOLARCHAIN_SERVICE_ENTITY_ROOT            = "/snapshots/entity"
        SCHOLARCHAIN_SERVICE_NEPTUNE_ENDPOINT       = "https://graph.cluster-mock.us-east-1.neptune.amazonaws.com:8182"
        SCHOLARCHAIN_SERVICE_SEMANTIC_BUCKET        = "scholarchain-course-000000000001-data"
        SCHOLARCHAIN_SERVICE_VECTOR_BUCKET          = "scholarchain-course-000000000001-vectors"
        SCHOLARCHAIN_SERVICE_EMBEDDING_MODEL        = "amazon.titan-embed-text-v2:0"
        SCHOLARCHAIN_SERVICE_EMBEDDING_REVISION     = "mock-revision"
        SCHOLARCHAIN_SERVICE_EMBEDDING_DIMENSION    = "256"
        SCHOLARCHAIN_SERVICE_EMBEDDING_PROVIDER     = "bedrock"
        SCHOLARCHAIN_SERVICE_TABLE_RunLedger        = "scholarchain-course-RunLedger"
        SCHOLARCHAIN_SERVICE_TABLE_EntityLinkCache  = "scholarchain-course-EntityLinkCache"
        SCHOLARCHAIN_SERVICE_TABLE_QuerySession     = "scholarchain-course-QuerySession"
        SCHOLARCHAIN_SERVICE_TABLE_EvidenceBundle   = "scholarchain-course-EvidenceBundle"
        SCHOLARCHAIN_SERVICE_TABLE_ArtifactRegistry = "scholarchain-course-ArtifactRegistry"
        SCHOLARCHAIN_SERVICE_GRAPH_BUCKET           = "scholarchain-course-000000000001-data"
        SCHOLARCHAIN_SERVICE_NEPTUNE_LOAD_ROLE_ARN  = "arn:aws:iam::000000000001:role/scholarchain-course-neptune-import"
        SCHOLARCHAIN_SERVICE_LOAD_STEPS             = "graph,vectors"
        SCHOLARCHAIN_SERVICE_LOAD_MAX_VECTORS       = "10000"
        SCHOLARCHAIN_SERVICE_LOAD_DEADLINE_MS       = "2700000"
        SCHOLARCHAIN_SERVICE_CODE_REVISION          = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
      }
    )
    error_message = "The loader environment must be exactly the README contract, wired from the runtime settings and existing resources."
  }

  assert {
    condition = (
      toset(flatten([for s in jsondecode(aws_iam_role_policy.ecs_loader[0].policy).Statement : s.Action])) == toset([
        "s3:PutObject", "s3:GetObject", "s3:ListBucket", "dynamodb:GetItem", "dynamodb:PutItem",
        "neptune-db:StartLoaderJob", "neptune-db:GetLoaderJobStatus", "s3vectors:PutVectors",
        "bedrock:InvokeModel", "elasticfilesystem:ClientMount"
      ]) &&
      alltrue([for s in jsondecode(aws_iam_role_policy.ecs_loader[0].policy).Statement : s.Effect == "Allow" && !contains(flatten([s.Resource]), "*")])
    )
    error_message = "The loader task role grants only the README actions, never iam:PassRole, and never a wildcard resource."
  }

  assert {
    condition = (
      { for s in jsondecode(aws_iam_role_policy.ecs_loader[0].policy).Statement : s.Sid => s }["StageRunObjects"].Resource == [
        "arn:aws:s3:::scholarchain-course-000000000001-data/graph/v1/${var.runtime.graph_run_id}/*",
        "arn:aws:s3:::scholarchain-course-000000000001-data/semantic-context/v1/${var.runtime.graph_run_id}/*"
      ] &&
      { for s in jsondecode(aws_iam_role_policy.ecs_loader[0].policy).Statement : s.Sid => s }["ListRunSemanticPrefix"].Condition.StringLike["s3:prefix"] == ["semantic-context/v1/${var.runtime.graph_run_id}/*"] &&
      { for s in jsondecode(aws_iam_role_policy.ecs_loader[0].policy).Statement : s.Sid => s }["EmbedTitanV2"].Resource == ["arn:aws:bedrock:us-east-1::foundation-model/amazon.titan-embed-text-v2:0"] &&
      { for s in jsondecode(aws_iam_role_policy.ecs_loader[0].policy).Statement : s.Sid => s }["NeptuneBulkLoad"].Resource == ["arn:aws:neptune-db:us-east-1:000000000001:cluster-MOCKRESOURCEID/*"] &&
      length({ for s in jsondecode(aws_iam_role_policy.ecs_loader[0].policy).Statement : s.Sid => s }["PutVectors"].Resource) == 5 &&
      length({ for s in jsondecode(aws_iam_role_policy.ecs_loader[0].policy).Statement : s.Sid => s }["RunLedgerAndRegistry"].Resource) == 2
    )
    error_message = "Loader object, list, model, Neptune, vector and table access must be scoped to the configured run and resources."
  }

  assert {
    condition = (
      contains(jsondecode(aws_efs_file_system_policy.snapshot.policy).Statement[1].Principal.AWS, "arn:aws:iam::000000000001:role/scholarchain-course-ecs-loader") &&
      jsondecode(aws_efs_file_system_policy.snapshot.policy).Statement[1].Action == "elasticfilesystem:ClientMount" &&
      !contains(flatten([for s in jsondecode(aws_iam_role_policy.ecs_execution.policy).Statement : s.Resource if s.Sid == "WriteContainerLogs"]), "arn:aws:logs:us-east-1:000000000001:log-group:/scholarchain/course/ecs/loader:log-stream:*")
    )
    error_message = "The loader mounts the snapshot read-only through the file-system policy; its logs go through its own execution role (tests/model_proxy.tftest.hcl), not the shared one."
  }

  assert {
    condition     = output.loader.container == "loader" && output.loader.log_stream_prefix == "loader/loader" && output.loader.vector_indexes == sort(tolist(local.vector_indexes))
    error_message = "The run stage needs the loader outputs."
  }
}

# Plan-time loader bounds: the human may raise the deadline (90 minutes) and the vector cap
# (15,000) from measurement; anything beyond the validated ranges fails the plan.
run "loader_bounds_raised" {
  command = plan

  variables {
    enable_runtime     = true
    enable_neptune     = true
    artifact_revision  = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    loader_deadline_ms = 5400000
    loader_max_vectors = 15000
    runtime = {
      inbound_cidrs      = ["192.0.2.1/32"]
      graph_run_id       = "run:v1:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
      entity_run_id      = "run:v1:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
      window_start       = 2020
      window_end         = 2024
      embedding_revision = "mock-revision"
    }
  }

  assert {
    condition     = local.loader_vars["LOAD_DEADLINE_MS"] == "5400000" && local.loader_vars["LOAD_MAX_VECTORS"] == "15000"
    error_message = "The loader deadline and vector cap must be wired from their variables."
  }
}

run "loader_vector_cap_above_limit" {
  command = plan
  variables {
    loader_max_vectors = 15001
  }
  expect_failures = [var.loader_max_vectors]
}

run "loader_deadline_above_limit" {
  command = plan
  variables {
    loader_deadline_ms = 7200001
  }
  expect_failures = [var.loader_deadline_ms]
}
