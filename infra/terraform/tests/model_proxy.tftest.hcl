# External model proxy (model-proxy contract v1) and the loader execution-role repair (review A1).
# Mocked plans only: no credentials, no AWS calls. Role, secret and resource ARNs are overridden so
# the IAM documents are known at plan time and can be compared exactly.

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
  target          = aws_iam_role.ecs_loader_execution
  override_during = plan
  values          = { arn = "arn:aws:iam::000000000001:role/scholarchain-course-ecs-loader-execution" }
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
  target          = aws_dynamodb_table.service_state
  override_during = plan
  values          = { arn = "arn:aws:dynamodb:us-east-1:000000000001:table/state" }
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
  values          = { arn = "arn:aws:secretsmanager:us-east-1:000000000001:secret:scholarchain-course/runtime/mock-AAAAAA" }
}
override_resource {
  target          = aws_secretsmanager_secret.model["embed"]
  override_during = plan
  values          = { arn = "arn:aws:secretsmanager:us-east-1:000000000001:secret:scholarchain-course/model/voyage-api-key-VVVVVV" }
}
override_resource {
  target          = aws_secretsmanager_secret.model["synthesize"]
  override_during = plan
  values          = { arn = "arn:aws:secretsmanager:us-east-1:000000000001:secret:scholarchain-course/model/anthropic-api-key-AAAAAA" }
}

variables {
  account_id        = "000000000001"
  enable_runtime    = true
  enable_neptune    = true
  artifact_revision = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
  runtime = {
    inbound_cidrs      = ["192.0.2.1/32"]
    graph_run_id       = "run:v1:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    entity_run_id      = "run:v1:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
    window_start       = 2020
    window_end         = 2024
    embedding_revision = "voyage-4-lite-256-v1"
  }
}

# Switch off (the default): no proxy resource of any kind, Bedrock providers, and the loader uses its
# own secret-free execution role.
run "proxy_off" {
  command = plan

  assert {
    condition = (
      length(aws_lambda_function.model_proxy) == 0 && length(aws_secretsmanager_secret.model) == 0 &&
      length(aws_iam_role.model_proxy) == 0 && length(aws_iam_role_policy.model_proxy) == 0 &&
      length(aws_cloudwatch_log_group.model_proxy) == 0 &&
      !contains(keys(aws_vpc_endpoint.interface), "lambda") && !contains(keys(aws_security_group.role), "endpoint-lambda") &&
      length([for k, c in local.connections : k if c.to == "endpoint-lambda"]) == 0 &&
      output.model_proxy == null
    )
    error_message = "With enable_external_model_proxy = false no function, secret, role, log group, endpoint or rule may exist."
  }

  assert {
    condition = (
      { for e in jsondecode(aws_ecs_task_definition.role["query"].container_definitions)[0].environment : e.name => e.value }["SCHOLARCHAIN_SERVICE_EMBEDDING_PROVIDER"] == "bedrock" &&
      { for e in jsondecode(aws_ecs_task_definition.role["query"].container_definitions)[0].environment : e.name => e.value }["SCHOLARCHAIN_SERVICE_SYNTHESIS_PROVIDER"] == "bedrock" &&
      { for e in jsondecode(aws_ecs_task_definition.role["query"].container_definitions)[0].environment : e.name => e.value }["SCHOLARCHAIN_SERVICE_EMBEDDING_MODEL"] == "amazon.titan-embed-text-v2:0" &&
      { for e in jsondecode(aws_ecs_task_definition.role["query"].container_definitions)[0].environment : e.name => e.value }["SCHOLARCHAIN_SERVICE_SYNTHESIS_MODEL"] == "amazon.nova-micro-v1:0" &&
      length([for e in jsondecode(aws_ecs_task_definition.role["query"].container_definitions)[0].environment : e if endswith(e.name, "_FUNCTION_ARN")]) == 0 &&
      length([for e in jsondecode(aws_ecs_task_definition.loader[0].container_definitions)[0].environment : e if endswith(e.name, "_FUNCTION_ARN")]) == 0
    )
    error_message = "Bedrock is the default provider and no proxy ARN is configured without the switch."
  }

  assert {
    condition = alltrue([
      for p in concat([for r, pol in aws_iam_role_policy.ecs_runtime : pol.policy], [aws_iam_role_policy.ecs_loader[0].policy, aws_iam_role_policy.ecs_execution.policy]) :
      !contains(flatten([for s in jsondecode(p).Statement : s.Action]), "lambda:InvokeFunction")
    ])
    error_message = "No ECS role may invoke Lambda while the proxy is disabled."
  }

  # Review finding A1: the loader's execution role is dedicated and cannot read any secret.
  assert {
    condition = (
      aws_iam_role.ecs_loader_execution[0].name == "scholarchain-course-ecs-loader-execution" &&
      aws_ecs_task_definition.loader[0].execution_role_arn == "arn:aws:iam::000000000001:role/scholarchain-course-ecs-loader-execution" &&
      aws_ecs_task_definition.loader[0].task_role_arn == "arn:aws:iam::000000000001:role/scholarchain-course-ecs-loader" &&
      toset(flatten([for s in jsondecode(aws_iam_role_policy.ecs_loader_execution[0].policy).Statement : s.Action])) == toset([
        "ecr:GetAuthorizationToken", "ecr:BatchGetImage", "ecr:GetDownloadUrlForLayer", "ecr:BatchCheckLayerAvailability",
        "logs:CreateLogStream", "logs:PutLogEvents"
      ]) &&
      length([for a in flatten([for s in jsondecode(aws_iam_role_policy.ecs_loader_execution[0].policy).Statement : s.Action]) : a if startswith(a, "secretsmanager:")]) == 0 &&
      { for s in jsondecode(aws_iam_role_policy.ecs_loader_execution[0].policy).Statement : s.Sid => s }["PullJobsImage"].Resource == ["arn:aws:ecr:us-east-1:000000000001:repository/scholarchain/course/jobs"] &&
      { for s in jsondecode(aws_iam_role_policy.ecs_loader_execution[0].policy).Statement : s.Sid => s }["WriteLoaderLogs"].Resource == ["arn:aws:logs:us-east-1:000000000001:log-group:/scholarchain/course/ecs/loader:log-stream:*"] &&
      !contains(flatten([for s in jsondecode(aws_iam_role_policy.ecs_execution.policy).Statement : s.Resource if s.Sid == "WriteContainerLogs"]), "arn:aws:logs:us-east-1:000000000001:log-group:/scholarchain/course/ecs/loader:log-stream:*") &&
      output.loader.execution_role == "arn:aws:iam::000000000001:role/scholarchain-course-ecs-loader-execution"
    )
    error_message = "The loader must use its own execution role: jobs image pull and loader logs only, and no Secrets Manager action."
  }
}

# Switch on, as in environments/course.tfvars: two private-invoke functions, one empty secret each,
# the Lambda endpoint, and exact-ARN invoke grants. The reservation here is the contract default 2;
# the course file overrides it to -1 (course_tfvars_no_reservation).
run "proxy_on_course" {
  command = plan

  variables {
    enable_external_model_proxy = true
    model_proxy_package         = "tests/fixtures/model-proxy-fixture.zip"
    embedding_provider          = "voyage-lambda"
    synthesis_provider          = "anthropic-lambda"
  }

  assert {
    condition = (
      toset(keys(aws_lambda_function.model_proxy)) == toset(["embed", "synthesize"]) &&
      aws_lambda_function.model_proxy["embed"].function_name == "scholarchain-course-model-embed" &&
      aws_lambda_function.model_proxy["synthesize"].function_name == "scholarchain-course-model-synthesize" &&
      aws_lambda_function.model_proxy["embed"].handler == "scholarchain_model_proxy.embed.handler" &&
      aws_lambda_function.model_proxy["synthesize"].handler == "scholarchain_model_proxy.synthesize.handler" &&
      alltrue([for fn in aws_lambda_function.model_proxy :
        fn.runtime == "python3.12" && fn.architectures == tolist(["arm64"]) && fn.memory_size == 256 && fn.timeout == 60 &&
        fn.reserved_concurrent_executions == 2 && length(fn.vpc_config) == 0 && fn.package_type == "Zip" &&
        fn.source_code_hash == filebase64sha256("tests/fixtures/model-proxy-fixture.zip")
      ])
    )
    error_message = "Each proxy is python3.12/arm64, 256 MB, 60 s, reserved concurrency 2, outside any VPC, with the package hash."
  }

  assert {
    condition = (
      one(aws_lambda_function.model_proxy["embed"].environment).variables == tomap({
        PROVIDER_SECRET_ARN = "arn:aws:secretsmanager:us-east-1:000000000001:secret:scholarchain-course/model/voyage-api-key-VVVVVV"
        ALLOWED_MODEL       = "voyage-4-lite"
        ALLOWED_DIMENSION   = "256"
      }) &&
      one(aws_lambda_function.model_proxy["synthesize"].environment).variables == tomap({
        PROVIDER_SECRET_ARN = "arn:aws:secretsmanager:us-east-1:000000000001:secret:scholarchain-course/model/anthropic-api-key-AAAAAA"
        ALLOWED_MODEL       = "claude-haiku-5-5"
      })
    )
    error_message = "The Lambda environment is exactly the contract: its own secret ARN, the allowed model and (embed only) the dimension."
  }

  assert {
    condition = (
      aws_secretsmanager_secret.model["embed"].name == "scholarchain-course/model/voyage-api-key" &&
      aws_secretsmanager_secret.model["synthesize"].name == "scholarchain-course/model/anthropic-api-key" &&
      alltrue([for g in aws_cloudwatch_log_group.model_proxy : g.retention_in_days == 7]) &&
      aws_cloudwatch_log_group.model_proxy["embed"].name == "/aws/lambda/scholarchain-course-model-embed"
    )
    error_message = "Two contract-named secrets and one retained log group per function."
  }

  # Each Lambda role reaches only its own secret and its own log group.
  assert {
    condition = alltrue([for key, pol in aws_iam_role_policy.model_proxy :
      toset(flatten([for s in jsondecode(pol.policy).Statement : s.Action])) == toset(["logs:CreateLogStream", "logs:PutLogEvents", "secretsmanager:GetSecretValue"]) &&
      flatten([for s in jsondecode(pol.policy).Statement : s.Resource if contains(flatten([s.Action]), "secretsmanager:GetSecretValue")]) == [aws_secretsmanager_secret.model[key].arn] &&
      { for s in jsondecode(pol.policy).Statement : s.Sid => s }["WriteOwnLogs"].Resource == ["arn:aws:logs:us-east-1:000000000001:log-group:/aws/lambda/scholarchain-course-model-${key}:log-stream:*"]
    ])
    error_message = "A proxy role may read only its own secret and write only its own log group."
  }

  assert {
    condition = (
      !contains(flatten([for s in jsondecode(aws_iam_role_policy.model_proxy["embed"].policy).Statement : s.Resource]), aws_secretsmanager_secret.model["synthesize"].arn) &&
      !contains(flatten([for s in jsondecode(aws_iam_role_policy.model_proxy["synthesize"].policy).Statement : s.Resource]), aws_secretsmanager_secret.model["embed"].arn)
    )
    error_message = "Neither proxy role may reach the other proxy's secret."
  }

  # Exact-ARN invoke grants (contract v1.1): loader embed only; query and jobs embed and
  # synthesize; nobody else.
  assert {
    condition = (
      { for s in jsondecode(aws_iam_role_policy.ecs_loader[0].policy).Statement : s.Sid => s }["InvokeEmbeddingProxy"].Resource == ["arn:aws:lambda:us-east-1:000000000001:function:scholarchain-course-model-embed"] &&
      alltrue([for role in ["query", "jobs"] :
        { for s in jsondecode(aws_iam_role_policy.ecs_runtime[role].policy).Statement : s.Sid => s }["InvokeModelProxies"].Action == ["lambda:InvokeFunction"] &&
        { for s in jsondecode(aws_iam_role_policy.ecs_runtime[role].policy).Statement : s.Sid => s }["InvokeModelProxies"].Resource == [
          "arn:aws:lambda:us-east-1:000000000001:function:scholarchain-course-model-embed",
          "arn:aws:lambda:us-east-1:000000000001:function:scholarchain-course-model-synthesize"
        ] &&
        length([for a in flatten([for s in jsondecode(aws_iam_role_policy.ecs_runtime[role].policy).Statement : s.Action]) : a if startswith(a, "lambda:")]) == 1
      ]) &&
      alltrue([for s in concat(jsondecode(aws_iam_role_policy.ecs_loader[0].policy).Statement, jsondecode(aws_iam_role_policy.ecs_runtime["query"].policy).Statement, jsondecode(aws_iam_role_policy.ecs_runtime["jobs"].policy).Statement) :
        !contains(flatten([s.Action]), "lambda:InvokeFunction") || alltrue([for r in flatten([s.Resource]) :
      can(regex("^arn:aws:lambda:us-east-1:000000000001:function:scholarchain-course-model-(embed|synthesize)$", r))])]) &&
      alltrue([for p in [aws_iam_role_policy.ecs_runtime["read"].policy, aws_iam_role_policy.ecs_execution.policy, aws_iam_role_policy.ecs_loader_execution[0].policy] :
      length([for a in flatten([for s in jsondecode(p).Statement : s.Action]) : a if startswith(a, "lambda:")]) == 0])
    )
    error_message = "Only the loader (embed) and the query and jobs roles (embed, synthesize) may invoke, on exact unqualified function ARNs; read and the execution roles get no lambda action."
  }

  # No ECS role gets a provider secret; the loader execution role gets no secret at all.
  assert {
    condition = (
      length([for a in flatten([for s in jsondecode(aws_iam_role_policy.ecs_loader_execution[0].policy).Statement : s.Action]) : a if startswith(a, "secretsmanager:")]) == 0 &&
      alltrue([for p in concat([for r, pol in aws_iam_role_policy.ecs_runtime : pol.policy], [aws_iam_role_policy.ecs_loader[0].policy, aws_iam_role_policy.ecs_execution.policy]) :
        !contains(flatten([for s in jsondecode(p).Statement : s.Resource]), aws_secretsmanager_secret.model["embed"].arn) &&
        !contains(flatten([for s in jsondecode(p).Statement : s.Resource]), aws_secretsmanager_secret.model["synthesize"].arn)
      ]) &&
      !contains(keys(jsondecode(aws_ecs_task_definition.loader[0].container_definitions)[0]), "secrets")
    )
    error_message = "Provider keys are readable only by their proxy function."
  }

  assert {
    condition = (
      aws_vpc_endpoint.interface["lambda"].service_name == "com.amazonaws.us-east-1.lambda" &&
      aws_vpc_endpoint.interface["lambda"].private_dns_enabled &&
      aws_vpc_endpoint.interface["lambda"].vpc_endpoint_type == "Interface" &&
      length(aws_vpc_endpoint.interface) == 7 &&
      contains(keys(aws_vpc_endpoint.interface), "bedrock-runtime") &&
      toset([for k, c in local.connections : c.from if c.to == "endpoint-lambda" && c.port == 443]) == toset(["query", "jobs"]) &&
      length([for k, c in local.connections : k if c.to == "endpoint-lambda"]) == 2 &&
      contains(keys(aws_vpc_security_group_egress_rule.role), "query-lambda-endpoint") &&
      contains(keys(aws_vpc_security_group_egress_rule.role), "jobs-lambda-endpoint")
    )
    error_message = "The Lambda interface endpoint uses private DNS and admits 443 from the query and loader (jobs) groups only; Bedrock endpoints stay."
  }

  assert {
    condition = (
      jsondecode(aws_vpc_endpoint.interface["lambda"].policy).Statement[0].Action == "lambda:InvokeFunction" &&
      toset(jsondecode(aws_vpc_endpoint.interface["lambda"].policy).Statement[0].Resource) == toset([
        "arn:aws:lambda:us-east-1:000000000001:function:scholarchain-course-model-embed",
        "arn:aws:lambda:us-east-1:000000000001:function:scholarchain-course-model-embed:*",
        "arn:aws:lambda:us-east-1:000000000001:function:scholarchain-course-model-synthesize",
        "arn:aws:lambda:us-east-1:000000000001:function:scholarchain-course-model-synthesize:*"
      ]) &&
      jsondecode(aws_vpc_endpoint.interface["lambda"].policy).Statement[0].Condition.ArnEquals["aws:PrincipalArn"] == [
        "arn:aws:iam::000000000001:role/scholarchain-course-ecs-query",
        "arn:aws:iam::000000000001:role/scholarchain-course-ecs-jobs",
        "arn:aws:iam::000000000001:role/scholarchain-course-ecs-loader"
      ] &&
      # The constructed jobs principal names the role Terraform actually creates.
      aws_iam_role.ecs["jobs"].name == "scholarchain-course-ecs-jobs"
    )
    error_message = "The Lambda endpoint policy allows only InvokeFunction on the two proxies, by the query, jobs and loader roles."
  }

  assert {
    condition = (
      { for e in jsondecode(aws_ecs_task_definition.role["query"].container_definitions)[0].environment : e.name => e.value }["SCHOLARCHAIN_SERVICE_EMBEDDING_PROVIDER"] == "voyage-lambda" &&
      { for e in jsondecode(aws_ecs_task_definition.role["query"].container_definitions)[0].environment : e.name => e.value }["SCHOLARCHAIN_SERVICE_SYNTHESIS_PROVIDER"] == "anthropic-lambda" &&
      { for e in jsondecode(aws_ecs_task_definition.role["query"].container_definitions)[0].environment : e.name => e.value }["SCHOLARCHAIN_SERVICE_EMBEDDING_MODEL"] == "voyage-4-lite" &&
      { for e in jsondecode(aws_ecs_task_definition.role["query"].container_definitions)[0].environment : e.name => e.value }["SCHOLARCHAIN_SERVICE_EMBEDDING_REVISION"] == "voyage-4-lite-256-v1" &&
      { for e in jsondecode(aws_ecs_task_definition.role["query"].container_definitions)[0].environment : e.name => e.value }["SCHOLARCHAIN_SERVICE_EMBEDDING_DIMENSION"] == "256" &&
      { for e in jsondecode(aws_ecs_task_definition.role["query"].container_definitions)[0].environment : e.name => e.value }["SCHOLARCHAIN_SERVICE_SYNTHESIS_MODEL"] == "claude-haiku-5-5" &&
      { for e in jsondecode(aws_ecs_task_definition.role["query"].container_definitions)[0].environment : e.name => e.value }["SCHOLARCHAIN_SERVICE_EMBEDDING_FUNCTION_ARN"] == "arn:aws:lambda:us-east-1:000000000001:function:scholarchain-course-model-embed" &&
      { for e in jsondecode(aws_ecs_task_definition.role["query"].container_definitions)[0].environment : e.name => e.value }["SCHOLARCHAIN_SERVICE_SYNTHESIS_FUNCTION_ARN"] == "arn:aws:lambda:us-east-1:000000000001:function:scholarchain-course-model-synthesize"
    )
    error_message = "The services get the contract provider, model and function-ARN configuration."
  }

  assert {
    condition = (
      { for e in jsondecode(aws_ecs_task_definition.loader[0].container_definitions)[0].environment : e.name => e.value }["SCHOLARCHAIN_SERVICE_EMBEDDING_PROVIDER"] == "voyage-lambda" &&
      { for e in jsondecode(aws_ecs_task_definition.loader[0].container_definitions)[0].environment : e.name => e.value }["SCHOLARCHAIN_SERVICE_EMBEDDING_MODEL"] == "voyage-4-lite" &&
      { for e in jsondecode(aws_ecs_task_definition.loader[0].container_definitions)[0].environment : e.name => e.value }["SCHOLARCHAIN_SERVICE_EMBEDDING_FUNCTION_ARN"] == "arn:aws:lambda:us-east-1:000000000001:function:scholarchain-course-model-embed" &&
      !contains([for e in jsondecode(aws_ecs_task_definition.loader[0].container_definitions)[0].environment : e.name], "SCHOLARCHAIN_SERVICE_SYNTHESIS_FUNCTION_ARN")
    )
    error_message = "The loader gets the embed proxy ARN and never the synthesis one."
  }

  assert {
    condition = (
      contains(keys({ for s in jsondecode(aws_iam_role_policy.ecs_runtime["query"].policy).Statement : s.Sid => s }), "InvokeApprovedModels") &&
      contains(keys({ for s in jsondecode(aws_iam_role_policy.ecs_loader[0].policy).Statement : s.Sid => s }), "EmbedTitanV2") &&
      alltrue([for s in aws_ecs_service.role : !one(s.network_configuration).assign_public_ip])
    )
    error_message = "Bedrock IAM stays in place (still selectable) and no task gets a public IP."
  }
}

# Switch on without the runtime (foundation step): functions and empty secrets, but no paid endpoint.
run "proxy_on_foundation" {
  command = plan

  variables {
    enable_runtime              = false
    enable_neptune              = false
    runtime                     = null
    enable_external_model_proxy = true
    model_proxy_package         = "tests/fixtures/model-proxy-fixture.zip"
    embedding_provider          = "voyage-lambda"
    synthesis_provider          = "anthropic-lambda"
  }

  assert {
    condition = (
      length(aws_lambda_function.model_proxy) == 2 && length(aws_secretsmanager_secret.model) == 2 &&
      length(aws_vpc_endpoint.interface) == 0 && !contains(keys(aws_security_group.role), "endpoint-lambda") &&
      length(aws_ecs_task_definition.loader) == 0 && output.model_proxy.lambda_endpoint == false
    )
    error_message = "Without the runtime the proxy exists but no billable Lambda endpoint is created."
  }
}

run "reduced_quota_no_reservation" {
  command = plan

  variables {
    enable_external_model_proxy      = true
    model_proxy_package              = "tests/fixtures/model-proxy-fixture.zip"
    model_proxy_reserved_concurrency = -1
  }

  assert {
    condition     = alltrue([for fn in aws_lambda_function.model_proxy : fn.reserved_concurrent_executions == -1])
    error_message = "The reservation can be removed explicitly for a reduced-quota account."
  }
}

# The committed course value: environments/course.tfvars must set the reservation to -1 (reduced
# Lambda quota, UnreservedConcurrentExecutions = 10), and the plan built from that literal value must
# give both functions -1. Test files cannot load a tfvars file, so the value is read from its text;
# a missing or different assignment fails the regex or the assertion.
run "course_tfvars_no_reservation" {
  command = plan

  variables {
    enable_external_model_proxy      = true
    model_proxy_package              = "tests/fixtures/model-proxy-fixture.zip"
    embedding_provider               = "voyage-lambda"
    synthesis_provider               = "anthropic-lambda"
    model_proxy_reserved_concurrency = tonumber(one(regex("(?m)^model_proxy_reserved_concurrency\\s*=\\s*(-?[0-9]+)\\s*$", file("environments/course.tfvars"))))
  }

  assert {
    condition = (
      var.model_proxy_reserved_concurrency == -1 &&
      toset(keys(aws_lambda_function.model_proxy)) == toset(["embed", "synthesize"]) &&
      aws_lambda_function.model_proxy["embed"].reserved_concurrent_executions == -1 &&
      aws_lambda_function.model_proxy["synthesize"].reserved_concurrent_executions == -1
    )
    error_message = "environments/course.tfvars must plan both proxy functions with reserved_concurrent_executions = -1."
  }
}

# 0 would throttle every invoke (Lambda: "set its reserved concurrency to 0 ... stops your function
# from processing any events"), so the validation rejects it.
run "reserved_concurrency_zero_rejected" {
  command = plan
  variables {
    model_proxy_reserved_concurrency = 0
  }
  expect_failures = [var.model_proxy_reserved_concurrency]
}

run "proxy_package_missing" {
  command = plan
  variables {
    enable_external_model_proxy = true
    model_proxy_package         = "tests/fixtures/absent.zip"
  }
  expect_failures = [aws_lambda_function.model_proxy]
}

run "voyage_without_proxy" {
  command = plan
  variables {
    embedding_provider = "voyage-lambda"
  }
  expect_failures = [var.embedding_provider]
}

run "anthropic_without_proxy" {
  command = plan
  variables {
    synthesis_provider = "anthropic-lambda"
  }
  expect_failures = [var.synthesis_provider]
}

run "voyage_revision_mismatch" {
  command = plan
  variables {
    enable_external_model_proxy = true
    model_proxy_package         = "tests/fixtures/model-proxy-fixture.zip"
    embedding_provider          = "voyage-lambda"
    runtime = {
      inbound_cidrs      = ["192.0.2.1/32"]
      graph_run_id       = "run:v1:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
      entity_run_id      = "run:v1:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
      window_start       = 2020
      window_end         = 2024
      embedding_revision = "titan-v2-0-course-v1"
    }
  }
  expect_failures = [var.embedding_provider]
}

run "reserved_concurrency_above_contract" {
  command = plan
  variables {
    model_proxy_reserved_concurrency = 5
  }
  expect_failures = [var.model_proxy_reserved_concurrency]
}
