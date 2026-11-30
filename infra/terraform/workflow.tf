locals {
  machine_name = "${local.name}-bounded-pipeline"
  machine_arn  = "arn:${local.partition}:states:${local.region}:${var.account_id}:stateMachine:${local.machine_name}"
}

resource "aws_sqs_queue" "dead_letter" {
  name                      = "${local.name}-pipeline-dead-letter"
  kms_master_key_id         = aws_kms_key.pipeline.arn
  message_retention_seconds = 604800
}

resource "aws_sqs_queue" "pipeline_events" {
  name                       = "${local.name}-pipeline-events"
  kms_master_key_id          = aws_kms_key.pipeline.arn
  message_retention_seconds  = 86400
  visibility_timeout_seconds = 60
  receive_wait_time_seconds  = 10
  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.dead_letter.arn
    maxReceiveCount     = 3
  })
}

resource "aws_sqs_queue_redrive_allow_policy" "dead_letter" {
  queue_url = aws_sqs_queue.dead_letter.id
  redrive_allow_policy = jsonencode({
    redrivePermission = "byQueue"
    sourceQueueArns   = [aws_sqs_queue.pipeline_events.arn]
  })
}

resource "aws_cloudwatch_event_rule" "pipeline" {
  count = local.emr_enabled ? 1 : 0
  name  = "${local.name}-pipeline-terminal"
  event_pattern = jsonencode({
    source        = ["aws.states"]
    "detail-type" = ["Step Functions Execution Status Change"]
    detail = {
      stateMachineArn = [local.machine_arn]
      status          = ["SUCCEEDED", "FAILED", "TIMED_OUT", "ABORTED"]
    }
  })
}

resource "aws_cloudwatch_event_target" "pipeline" {
  count     = local.emr_enabled ? 1 : 0
  rule      = aws_cloudwatch_event_rule.pipeline[0].name
  target_id = "bounded-execution-status"
  arn       = aws_sqs_queue.pipeline_events.arn
  retry_policy {
    maximum_event_age_in_seconds = 600
    maximum_retry_attempts       = 3
  }
  dead_letter_config {
    arn = aws_sqs_queue.dead_letter.arn
  }
  input_transformer {
    input_paths    = { execution = "$.detail.executionArn", status = "$.detail.status", time = "$.time" }
    input_template = "{\"executionArn\":<execution>,\"status\":<status>,\"time\":<time>}"
  }
  depends_on = [aws_sqs_queue_policy.event_delivery]
}

resource "aws_sqs_queue_policy" "event_delivery" {
  for_each  = local.emr_enabled ? { events = aws_sqs_queue.pipeline_events.id, dlq = aws_sqs_queue.dead_letter.id } : {}
  queue_url = each.value
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow", Principal = { Service = "events.amazonaws.com" }, Action = "sqs:SendMessage",
      Resource  = each.key == "events" ? aws_sqs_queue.pipeline_events.arn : aws_sqs_queue.dead_letter.arn,
      Condition = { ArnEquals = { "aws:SourceArn" = aws_cloudwatch_event_rule.pipeline[0].arn } }
    }]
  })
}

resource "aws_iam_role" "step_functions" {
  count = local.emr_enabled ? 1 : 0
  name  = "${local.name}-step-functions"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect = "Allow", Action = "sts:AssumeRole", Principal = { Service = "states.amazonaws.com" }
      Condition = {
        ArnEquals    = { "aws:SourceArn" = local.machine_arn }
        StringEquals = { "aws:SourceAccount" = var.account_id }
      }
    }]
  })
}

resource "aws_iam_role_policy" "step_functions" {
  count = local.emr_enabled ? 1 : 0
  name  = "one-cluster-and-log-delivery"
  role  = aws_iam_role.step_functions[0].id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect   = "Allow", Action = ["elasticmapreduce:AddJobFlowSteps", "elasticmapreduce:DescribeStep", "elasticmapreduce:CancelSteps"],
        Resource = aws_emr_cluster.pipeline[0].arn
      },
      {
        # CloudWatch Logs delivery APIs do not support resource-level IAM.
        Effect = "Allow",
        Action = [
          "logs:CreateLogDelivery", "logs:GetLogDelivery", "logs:UpdateLogDelivery", "logs:DeleteLogDelivery",
          "logs:ListLogDeliveries", "logs:PutResourcePolicy", "logs:DescribeResourcePolicies", "logs:DescribeLogGroups"
        ],
        Resource = "*"
      }
    ]
  })
}

resource "aws_cloudwatch_log_group" "workflow" {
  count             = local.emr_enabled ? 1 : 0
  name              = "/aws/vendedlogs/states/${local.machine_name}"
  retention_in_days = 7
}

resource "aws_sfn_state_machine" "pipeline" {
  count    = local.emr_enabled ? 1 : 0
  name     = local.machine_name
  role_arn = aws_iam_role.step_functions[0].arn
  type     = "STANDARD"
  logging_configuration {
    include_execution_data = false
    level                  = "ALL"
    log_destination        = "${aws_cloudwatch_log_group.workflow[0].arn}:*"
  }
  definition = jsonencode({
    Comment        = "Runs the revision-pinned bounded Hadoop, ER, and Spark A1 sample."
    QueryLanguage  = "JSONata"
    StartAt        = "ValidateRun"
    TimeoutSeconds = 4800
    States = {
      ValidateRun = {
        Type = "Choice"
        Choices = [{
          # Optional `resume` object (Spark-only resume from existing upstream runs; the EMR step
          # re-validates every value and the upstream outputs before Spark and never runs Hadoop or
          # ER in that mode). Absent means the normal Hadoop -> ER -> Spark run.
          Condition = "{% $type($states.input.nonce) = 'string' and $exists($match($states.input.nonce, /^[a-z0-9-]{1,36}$/)) and $type($states.input.createdAt) = 'string' and $exists($match($states.input.createdAt, /^[0-9T:Z-]{20}$/)) and ($not($exists($states.input.resume)) or ($type($states.input.resume.hadoopRun) = 'string' and $exists($match($states.input.resume.hadoopRun, /^v1-[a-f0-9]{64}$/)) and $type($states.input.resume.erRun) = 'string' and $exists($match($states.input.resume.erRun, /^v1-[a-f0-9]{64}$/)) and $type($states.input.resume.snapshot) = 'string' and $exists($match($states.input.resume.snapshot, /^course-bounded-[a-f0-9]{16}$/)) and $type($states.input.resume.hadoopManifestSha256) = 'string' and $exists($match($states.input.resume.hadoopManifestSha256, /^[a-f0-9]{64}$/)) and $type($states.input.resume.upstreamNonce) = 'string' and $exists($match($states.input.resume.upstreamNonce, /^[a-z0-9-]{1,36}$/)) and $states.input.resume.upstreamNonce != $states.input.nonce)) %}"
          Next      = "RunEMR"
        }]
        Default = "InvalidRun"
      }
      InvalidRun = {
        Type  = "Fail"
        Error = "InvalidRunInput"
      }
      RunEMR = {
        Type           = "Task"
        Resource       = "arn:${local.partition}:states:::elasticmapreduce:addStep.sync"
        TimeoutSeconds = 4500
        Arguments = {
          ClusterId = aws_emr_cluster.pipeline[0].id
          Step = {
            Name            = "{% 'scholarchain-' & $states.input.nonce %}"
            ActionOnFailure = "CONTINUE"
            HadoopJarStep = {
              Jar = "command-runner.jar"
              # The four positional arguments, plus the ten resume words only when `resume` is set.
              Args = "{% $append(['/usr/bin/timeout', '--signal=TERM', '--kill-after=30s', '70m', '/usr/local/bin/scholarchain-emr-pipeline', '${local.bucket_name}', '${var.emr.revision}', $states.input.nonce, $states.input.createdAt], $exists($states.input.resume) ? ['--resume-hadoop-run', $states.input.resume.hadoopRun, '--resume-er-run', $states.input.resume.erRun, '--resume-snapshot', $states.input.resume.snapshot, '--resume-hadoop-manifest-sha256', $states.input.resume.hadoopManifestSha256, '--resume-upstream-nonce', $states.input.resume.upstreamNonce] : []) %}"
            }
          }
        }
        End = true
      }
    }
  })
  depends_on = [aws_iam_role_policy.step_functions]
}

resource "aws_iam_role" "pipeline_operator" {
  count = local.emr_enabled && var.deployment_operator_arn != null ? 1 : 0
  name  = "${local.name}-pipeline-operator"
  assume_role_policy = jsonencode({
    Version   = "2012-10-17"
    Statement = [{ Effect = "Allow", Action = "sts:AssumeRole", Principal = { AWS = var.deployment_operator_arn } }]
  })
}

resource "aws_iam_role_policy" "pipeline_operator" {
  count = local.emr_enabled && var.deployment_operator_arn != null ? 1 : 0
  name  = "start-and-observe-pipeline"
  role  = aws_iam_role.pipeline_operator[0].id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect   = "Allow", Action = ["states:StartExecution", "states:ListExecutions"],
        Resource = local.machine_arn
      },
      {
        Effect   = "Allow", Action = ["states:DescribeExecution"],
        Resource = "arn:${local.partition}:states:${local.region}:${var.account_id}:execution:${local.machine_name}:*"
      },
      {
        Effect   = "Allow", Action = ["elasticmapreduce:DescribeCluster"],
        Resource = aws_emr_cluster.pipeline[0].arn
      }
    ]
  })
}
