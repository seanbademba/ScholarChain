# Neptune bulk-load diagnostic task definition (Phase 14 recovery). Mocked plans only: no
# credentials, no AWS calls. The mock and override header is copied from model_proxy.tftest.hcl.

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

# Enabled with the loader: family, existing loader roles, size, awsvpc, logs, no secrets, and the
# exact GET-only command.
run "diag_on" {
  command = plan

  assert {
    condition = (
      length(aws_ecs_task_definition.neptune_diag) == 1 &&
      aws_ecs_task_definition.neptune_diag[0].family == "scholarchain-course-neptune-diag" &&
      aws_ecs_task_definition.neptune_diag[0].task_role_arn == "arn:aws:iam::000000000001:role/scholarchain-course-ecs-loader" &&
      aws_ecs_task_definition.neptune_diag[0].execution_role_arn == "arn:aws:iam::000000000001:role/scholarchain-course-ecs-loader-execution" &&
      aws_ecs_task_definition.neptune_diag[0].cpu == "256" && aws_ecs_task_definition.neptune_diag[0].memory == "512" &&
      aws_ecs_task_definition.neptune_diag[0].network_mode == "awsvpc" &&
      aws_ecs_task_definition.neptune_diag[0].requires_compatibilities == toset(["FARGATE"])
    )
    error_message = "The diagnostic must be scholarchain-course-neptune-diag, 256/512 awsvpc Fargate, with the existing loader task and execution roles."
  }

  assert {
    condition = (
      jsondecode(aws_ecs_task_definition.neptune_diag[0].container_definitions)[0].image ==
      "000000000001.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/jobs:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" &&
      jsondecode(aws_ecs_task_definition.neptune_diag[0].container_definitions)[0].image ==
      jsondecode(aws_ecs_task_definition.loader[0].container_definitions)[0].image
    )
    error_message = "The diagnostic must use exactly the loader's jobs image reference."
  }

  assert {
    condition = (
      jsondecode(aws_ecs_task_definition.neptune_diag[0].container_definitions)[0].logConfiguration.options ==
      { "awslogs-group" = aws_cloudwatch_log_group.loader[0].name, "awslogs-region" = "us-east-1", "awslogs-stream-prefix" = "diag" }
    )
    error_message = "Logs go to the existing loader log group with the diag stream prefix."
  }

  assert {
    condition = (
      !can(jsondecode(aws_ecs_task_definition.neptune_diag[0].container_definitions)[0].secrets) &&
      { for e in jsondecode(aws_ecs_task_definition.neptune_diag[0].container_definitions)[0].environment : e.name => e.value } == {
        LOAD_ID        = "a687afa1-9ff7-47f5-9b8f-d96660098564"
        NEPTUNE_TARGET = "graph.cluster-mock.us-east-1.neptune.amazonaws.com:8182"
      } &&
      jsondecode(aws_ecs_task_definition.neptune_diag[0].container_definitions)[0].portMappings == []
    )
    error_message = "No secrets, no ports, and only LOAD_ID and NEPTUNE_TARGET in the environment."
  }

  assert {
    condition = (
      jsondecode(aws_ecs_task_definition.neptune_diag[0].container_definitions)[0].entryPoint == ["bash", "-c"] &&
      jsondecode(aws_ecs_task_definition.neptune_diag[0].container_definitions)[0].command == [local.neptune_diag_script]
    )
    error_message = "entryPoint must be [bash, -c] and the command exactly the reviewed diagnostic script."
  }

  # The exact Neptune call: one signed GET on /loader/<id> with details and errors; no POST, no
  # DELETE, no -X, no request body, no bare /loader, no openCypher/gremlin/sparql, no xtrace.
  assert {
    condition = (
      length(regexall("--aws-sigv4", local.neptune_diag_script)) == 1 &&
      strcontains(local.neptune_diag_script,
      "curl -sS --max-time 60 --aws-sigv4 'aws:amz:us-east-1:neptune-db' --user \"$AK:$SK\" -H \"x-amz-security-token: $TOKEN\" \"https://$NEPTUNE_TARGET/loader/$LOAD_ID?details=true&errors=true&page=1&errorsPerPage=50\" || rc=$?") &&
      strcontains(local.neptune_diag_script, "exec timeout 120 bash -c") &&
      length(regexall("(?i)post|delete|put\\b|-X |--request|--data|-d |opencypher|gremlin|sparql|set -x|/loader[\"' ]|/loader$", local.neptune_diag_script)) == 0 &&
      length(regexall("echo[^\\n]*\\$(AK|SK|TOKEN|creds)", local.neptune_diag_script)) == 0
    )
    error_message = "The script must make exactly one signed GET on /loader/<LOAD_ID> and never POST, query, trace or echo credentials."
  }

  # Recovery repair 2: the VPC link V2 target key is integrationTarget (AWS OpenAPI extension name).
  assert {
    condition = alltrue([
      for path, ops in jsondecode(aws_api_gateway_rest_api.api[0].body).paths : alltrue([
        for method, op in ops : op["x-amazon-apigateway-integration"].integrationTarget == "arn:aws:elasticloadbalancing:us-east-1:000000000001:loadbalancer/app/mock/aaaaaaaaaaaaaaaa" &&
        !contains(keys(op["x-amazon-apigateway-integration"]), "integration-target")
      ])
    ])
    error_message = "Every integration must name the ALB in integrationTarget, never integration-target."
  }

  # Recovery repair 3: every one of the ten route/method responses is keyed "200", never default.
  assert {
    condition = (
      length(flatten([for path, ops in jsondecode(aws_api_gateway_rest_api.api[0].body).paths : [for method, op in ops : method]])) == 10 &&
      alltrue(flatten([
        for path, ops in jsondecode(aws_api_gateway_rest_api.api[0].body).paths : [
          for method, op in ops : keys(op.responses) == ["200"] && !contains(keys(op.responses), "default")
        ]
      ]))
    )
    error_message = "All ten route/method responses must be keyed \"200\" and none may use default."
  }
}

# Loader disabled (runtime off): no diagnostic task definition.
run "diag_off" {
  command = plan

  variables {
    enable_runtime = false
  }

  assert {
    condition     = length(aws_ecs_task_definition.neptune_diag) == 0
    error_message = "The diagnostic exists only when the loader is enabled."
  }
}
