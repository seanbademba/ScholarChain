mock_provider "aws" {
  mock_data "aws_partition" {
    defaults = { partition = "aws" }
  }
}

variables {
  account_id = "000000000001"
}

run "bounded_default" {
  command = plan

  assert {
    condition     = length(aws_subnet.main) == 6 && length(aws_vpc_endpoint.interface) == 0 && alltrue([for subnet in aws_subnet.main : !subnet.map_public_ip_on_launch])
    error_message = "Default foundation must have private address assignment and no paid interface endpoints."
  }

  assert {
    condition     = length(aws_emr_cluster.pipeline) == 0 && length(aws_neptune_cluster.graph) == 0 && length(aws_ecs_service.role) == 0 && length(aws_lb.ingress) == 0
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
      certificate_arn    = "arn:aws:acm:us-east-1:000000000001:certificate/11111111-1111-1111-1111-111111111111"
      inbound_cidrs      = ["192.0.2.1/32"]
      principals_arn     = "arn:aws:secretsmanager:us-east-1:000000000001:secret:mock-principals-abc123"
      cursor_key_arn     = "arn:aws:secretsmanager:us-east-1:000000000001:secret:mock-cursor-abc123"
      graph_run_id       = "run:v1:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
      entity_run_id      = "run:v1:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
      window_start       = 2020
      window_end         = 2024
      embedding_revision = "mock-revision"
    }
    emr = {
      revision     = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
      kms_key_arn  = "arn:aws:kms:us-east-1:000000000001:key/22222222-2222-2222-2222-222222222222"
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
    condition     = aws_sqs_queue.pipeline_events.kms_master_key_id == var.emr.kms_key_arn && aws_sqs_queue.dead_letter.kms_master_key_id == var.emr.kms_key_arn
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
}
