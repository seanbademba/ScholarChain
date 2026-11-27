locals {
  notify_operations = var.budget_alert_email != null && var.alarm_key_arn != null
  vector_trail_name = "${local.name}-vector-data"
  vector_trail_arn  = "arn:${local.partition}:cloudtrail:${local.region}:${var.account_id}:trail/${local.vector_trail_name}"
  metric_namespace  = "ScholarChain/${var.environment}"
  metric_alarms = merge({
    queue-dead-letter = {
      namespace  = "AWS/SQS", metric = "ApproximateNumberOfMessagesVisible", limit = 1
      dimensions = { QueueName = aws_sqs_queue.dead_letter.name }
    }
    operational-throttles = {
      namespace  = "AWS/DynamoDB", metric = "ThrottledRequests", limit = 2
      dimensions = { TableName = aws_dynamodb_table.service_state.name, Operation = "PutItem" }
    }
    }, var.enable_runtime ? {
    api-errors = {
      namespace  = "AWS/ApplicationELB", metric = "HTTPCode_Target_5XX_Count", limit = 5
      dimensions = { LoadBalancer = aws_lb.ingress[0].arn_suffix }
    }
    vector-client-errors = {
      namespace  = local.metric_namespace, metric = "VectorApiErrors", limit = 3
      dimensions = {}
    }
    } : {}, local.emr_enabled ? {
    pipeline-failure = {
      namespace  = "AWS/States", metric = "ExecutionsFailed", limit = 1
      dimensions = { StateMachineArn = local.machine_arn }
    }
  } : {})
  dashboard_panels = concat(
    [
      { title = "Queue backlog and redrive", metrics = [
        ["AWS/SQS", "ApproximateNumberOfMessagesVisible", "QueueName", aws_sqs_queue.pipeline_events.name],
        ["AWS/SQS", "ApproximateNumberOfMessagesVisible", "QueueName", aws_sqs_queue.dead_letter.name]
      ], stat = "Maximum" },
      { title = "DynamoDB consumed units and write throttling", metrics = [
        ["AWS/DynamoDB", "ConsumedReadCapacityUnits", "TableName", aws_dynamodb_table.service_state.name],
        ["AWS/DynamoDB", "ConsumedWriteCapacityUnits", "TableName", aws_dynamodb_table.service_state.name],
        ["AWS/DynamoDB", "ThrottledRequests", "TableName", aws_dynamodb_table.service_state.name, "Operation", "PutItem"]
      ], stat = "Sum" }
    ],
    [for panel in [
      { title = "API target latency and ECS capacity", metrics = [
        ["AWS/ApplicationELB", "TargetResponseTime", "LoadBalancer", try(aws_lb.ingress[0].arn_suffix, ""), { stat = "p95" }],
        ["AWS/ECS", "CPUUtilization", "ClusterName", aws_ecs_cluster.services.name, "ServiceName", "query", { yAxis = "right" }],
        ["AWS/ECS", "CPUUtilization", "ClusterName", aws_ecs_cluster.services.name, "ServiceName", "jobs", { yAxis = "right" }],
        ["AWS/ECS", "CPUUtilization", "ClusterName", aws_ecs_cluster.services.name, "ServiceName", "read", { yAxis = "right" }]
      ], stat = "Average" },
      { title = "API responses and vector client events", metrics = [
        ["AWS/ApplicationELB", "HTTPCode_Target_4XX_Count", "LoadBalancer", try(aws_lb.ingress[0].arn_suffix, "")],
        ["AWS/ApplicationELB", "HTTPCode_Target_5XX_Count", "LoadBalancer", try(aws_lb.ingress[0].arn_suffix, "")],
        [local.metric_namespace, "VectorQueries"],
        [local.metric_namespace, "VectorApiErrors"]
      ], stat = "Sum" },
      { title = "Bedrock model usage and errors", metrics = [
        ["AWS/Bedrock", "InputTokenCount", "ModelId", var.synthesis_model_id],
        ["AWS/Bedrock", "OutputTokenCount", "ModelId", var.synthesis_model_id],
        ["AWS/Bedrock", "InputTokenCount", "ModelId", "amazon.titan-embed-text-v2:0"],
        ["AWS/Bedrock", "InvocationClientErrors", "ModelId", var.synthesis_model_id],
        ["AWS/Bedrock", "InvocationServerErrors", "ModelId", var.synthesis_model_id]
      ], stat = "Sum" }
    ] : panel if var.enable_runtime],
    [for panel in [{
      title = "Neptune writer load and query queue", metrics = [
        ["AWS/Neptune", "CPUUtilization", "DBInstanceIdentifier", "${local.name}-writer"],
        ["AWS/Neptune", "MainRequestQueuePendingRequests", "DBInstanceIdentifier", "${local.name}-writer"]
      ], stat = "Maximum"
    }] : panel if var.enable_neptune],
    [for panel in [{
      title = "EMR core capacity and pending applications", metrics = [
        ["AWS/ElasticMapReduce", "CoreNodesRunning", "JobFlowId", try(aws_emr_cluster.pipeline[0].id, "")],
        ["AWS/ElasticMapReduce", "AppsPending", "JobFlowId", try(aws_emr_cluster.pipeline[0].id, "")]
      ], stat = "Maximum"
    }] : panel if local.emr_enabled]
  )
}

resource "aws_sns_topic" "alerts" {
  count             = local.notify_operations ? 1 : 0
  name              = "${local.name}-operations"
  kms_master_key_id = var.alarm_key_arn
  lifecycle {
    precondition {
      condition     = startswith(var.alarm_key_arn, "arn:aws:kms:us-east-1:${var.account_id}:key/")
      error_message = "The alarm key must belong to the designated account."
    }
  }
}

resource "aws_sns_topic_policy" "alarm_publish" {
  count = local.notify_operations ? 1 : 0
  arn   = aws_sns_topic.alerts[0].arn
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect   = "Allow", Principal = { AWS = "arn:${local.partition}:iam::${var.account_id}:root" },
        Action   = ["sns:GetTopicAttributes", "sns:SetTopicAttributes", "sns:Subscribe", "sns:ListSubscriptionsByTopic"],
        Resource = aws_sns_topic.alerts[0].arn
      },
      {
        Effect   = "Allow", Principal = { Service = "cloudwatch.amazonaws.com" }, Action = "sns:Publish",
        Resource = aws_sns_topic.alerts[0].arn,
        Condition = {
          ArnLike      = { "aws:SourceArn" = "arn:${local.partition}:cloudwatch:${local.region}:${var.account_id}:alarm:${local.name}-*" }
          StringEquals = { "aws:SourceAccount" = var.account_id }
        }
      }
    ]
  })
}

resource "aws_sns_topic_subscription" "operations" {
  count      = local.notify_operations ? 1 : 0
  topic_arn  = aws_sns_topic.alerts[0].arn
  protocol   = "email"
  endpoint   = var.budget_alert_email
  depends_on = [aws_sns_topic_policy.alarm_publish]
}

resource "aws_cloudwatch_metric_alarm" "service" {
  for_each            = local.metric_alarms
  alarm_name          = "${local.name}-${each.key}"
  comparison_operator = "GreaterThanOrEqualToThreshold"
  evaluation_periods  = 1
  metric_name         = each.value.metric
  namespace           = each.value.namespace
  period              = 300
  statistic           = "Sum"
  threshold           = each.value.limit
  dimensions          = each.value.dimensions
  treat_missing_data  = "notBreaching"
  alarm_actions       = !local.notify_operations ? [] : [aws_sns_topic.alerts[0].arn]
}

resource "aws_cloudwatch_dashboard" "operations" {
  dashboard_name = local.name
  dashboard_body = jsonencode({
    widgets = [for i, panel in local.dashboard_panels : {
      type       = "metric", x = (i % 2) * 12, y = floor(i / 2) * 6, width = 12, height = 6
      properties = merge(panel, { view = "timeSeries", region = local.region, period = 300 })
    }]
  })
}

resource "aws_cloudwatch_log_group" "vector_audit" {
  count             = var.enable_runtime ? 1 : 0
  name              = "/scholarchain/${var.environment}/vectors-audit"
  retention_in_days = 7
}

resource "aws_iam_role" "vector_audit" {
  count = var.enable_runtime ? 1 : 0
  name  = "${local.name}-vector-audit"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow", Action = "sts:AssumeRole", Principal = { Service = "cloudtrail.amazonaws.com" }
      Condition = { StringEquals = { "aws:SourceArn" = local.vector_trail_arn } }
    }]
  })
}

resource "aws_iam_role_policy" "vector_audit" {
  count = var.enable_runtime ? 1 : 0
  name  = "publish-vector-audit"
  role  = aws_iam_role.vector_audit[0].id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect   = "Allow", Action = ["logs:CreateLogStream", "logs:PutLogEvents"]
      Resource = "${aws_cloudwatch_log_group.vector_audit[0].arn}:log-stream:${var.account_id}_CloudTrail_${local.region}*"
    }]
  })
}

resource "aws_cloudtrail" "vectors" {
  count                         = var.enable_runtime ? 1 : 0
  name                          = local.vector_trail_name
  s3_bucket_name                = aws_s3_bucket.lake.id
  s3_key_prefix                 = "logs/vector-audit"
  enable_logging                = true
  enable_log_file_validation    = true
  kms_key_id                    = aws_kms_key.vector_audit.arn
  include_global_service_events = false
  is_multi_region_trail         = false
  cloud_watch_logs_group_arn    = "${aws_cloudwatch_log_group.vector_audit[0].arn}:*"
  cloud_watch_logs_role_arn     = aws_iam_role.vector_audit[0].arn
  advanced_event_selector {
    name = "Project vector-index client requests"
    field_selector {
      field  = "eventCategory"
      equals = ["Data"]
    }
    field_selector {
      field  = "resources.type"
      equals = ["AWS::S3Vectors::Index"]
    }
    field_selector {
      field       = "resources.ARN"
      starts_with = ["${aws_s3vectors_vector_bucket.semantic.vector_bucket_arn}/index/"]
    }
    field_selector {
      field  = "eventName"
      equals = ["QueryVectors", "PutVectors", "GetVectors"]
    }
  }
  depends_on = [aws_s3_bucket_policy.lake, aws_iam_role_policy.vector_audit]
}

resource "aws_cloudwatch_log_metric_filter" "vector" {
  for_each = var.enable_runtime ? {
    VectorQueries   = "{ $.eventName = \"QueryVectors\" }"
    VectorApiErrors = "{ $.errorCode = * }"
  } : {}
  name           = each.key
  log_group_name = aws_cloudwatch_log_group.vector_audit[0].name
  pattern        = each.value
  metric_transformation {
    name      = each.key
    namespace = local.metric_namespace
    value     = "1"
  }
}
