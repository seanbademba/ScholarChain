# External model proxy (docs/agent-runs/phase-14/model-proxy-contract.md, v1).
#
# Two Lambda functions OUTSIDE any VPC call the fixed vendor hosts (api.voyageai.com and
# api.anthropic.com) through Lambda's own managed network, which has internet access. Each reads
# only its own key from Secrets Manager. The ECS tasks stay in private subnets (no public IP, no NAT)
# and call lambda:InvokeFunction (RequestResponse) on exact function ARNs through the Lambda
# interface endpoint with private DNS (network.tf, endpoint_groups).
#
# Not created, deliberately: function URLs, aws_lambda_permission resource policies (same-account
# identity policies are enough), API Gateway integrations, NAT gateways, and secret versions. The
# human sets each secret value out of band; Terraform never sees a key.
#
# Everything here is gated on var.enable_external_model_proxy (default false). Bedrock IAM,
# endpoints and variables are unchanged, so EMBEDDING_PROVIDER/SYNTHESIS_PROVIDER = bedrock still work.

locals {
  model_proxy_enabled = var.enable_external_model_proxy
  # The endpoint is billed per AZ-hour, so it exists only while the runtime (its only client) does.
  model_proxy_endpoint_enabled = local.model_proxy_enabled && var.enable_runtime
  model_proxy_functions = !local.model_proxy_enabled ? {} : {
    embed = {
      handler = "scholarchain_model_proxy.embed.handler"
      secret  = "voyage-api-key"
      vendor  = "Voyage AI"
      env     = { ALLOWED_MODEL = var.external_embedding_model, ALLOWED_DIMENSION = tostring(var.embedding_dimension) }
    }
    synthesize = {
      handler = "scholarchain_model_proxy.synthesize.handler"
      secret  = "anthropic-api-key"
      vendor  = "Anthropic"
      env     = { ALLOWED_MODEL = var.external_synthesis_model }
    }
  }
  model_proxy_package = startswith(var.model_proxy_package, "/") ? var.model_proxy_package : "${path.module}/${var.model_proxy_package}"
  # Exact names and ARNs, built from the contract names so IAM, the endpoint policy and the ECS
  # environment agree without depending on the function resources.
  model_proxy_names = { for key in ["embed", "synthesize"] : key => "${local.name}-model-${key}" }
  model_proxy_arns = !local.model_proxy_enabled ? {} : {
    for key, name in local.model_proxy_names : key => "arn:${local.partition}:lambda:${local.region}:${var.account_id}:function:${name}"
  }
  model_proxy_log_groups = { for key, name in local.model_proxy_names : key => "/aws/lambda/${name}" }
  # Principals allowed through the Lambda endpoint: the query and jobs task roles (embed and
  # synthesize, contract v1.1) and the snapshot loader task role (embed only). IAM still decides
  # which function each may call.
  model_proxy_callers = concat(
    [
      "arn:${local.partition}:iam::${var.account_id}:role/${local.name}-ecs-query",
      "arn:${local.partition}:iam::${var.account_id}:role/${local.name}-ecs-jobs"
    ],
    local.loader_enabled ? ["arn:${local.partition}:iam::${var.account_id}:role/${local.name}-ecs-loader"] : []
  )
  lambda_endpoint_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid = "InvokeOnlyTheModelProxies", Effect = "Allow", Principal = "*", Action = "lambda:InvokeFunction",
      # Lambda documents that an endpoint policy must list both the unqualified and qualified ARN.
      Resource  = flatten([for arn in values(local.model_proxy_arns) : [arn, "${arn}:*"]])
      Condition = { ArnEquals = { "aws:PrincipalArn" = local.model_proxy_callers } }
    }]
  })
}

resource "aws_secretsmanager_secret" "model" {
  for_each                = local.model_proxy_functions
  name                    = "${local.name}/model/${each.value.secret}"
  description             = "${each.value.vendor} API key (raw SecretString) for ${local.model_proxy_names[each.key]}. Created empty; the human sets the value out of band."
  recovery_window_in_days = local.protected ? 30 : 7
}

resource "aws_cloudwatch_log_group" "model_proxy" {
  for_each          = local.model_proxy_functions
  name              = local.model_proxy_log_groups[each.key]
  retention_in_days = 7
}

resource "aws_iam_role" "model_proxy" {
  for_each    = local.model_proxy_functions
  name        = local.model_proxy_names[each.key]
  description = "Execution role of the ${each.key} model proxy: its own log group and its own secret only."
  assume_role_policy = jsonencode({
    Version   = "2012-10-17"
    Statement = [{ Effect = "Allow", Principal = { Service = "lambda.amazonaws.com" }, Action = "sts:AssumeRole" }]
  })
}

resource "aws_iam_role_policy" "model_proxy" {
  for_each = local.model_proxy_functions
  name     = "own-log-group-and-secret"
  role     = aws_iam_role.model_proxy[each.key].id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        # The group is pre-created with retention, so no logs:CreateLogGroup.
        Sid      = "WriteOwnLogs", Effect = "Allow", Action = ["logs:CreateLogStream", "logs:PutLogEvents"],
        Resource = ["arn:${local.partition}:logs:${local.region}:${var.account_id}:log-group:${local.model_proxy_log_groups[each.key]}:log-stream:*"]
      },
      {
        Sid      = "ReadOwnProviderKey", Effect = "Allow", Action = ["secretsmanager:GetSecretValue"],
        Resource = [aws_secretsmanager_secret.model[each.key].arn]
      }
    ]
  })
}

resource "aws_lambda_function" "model_proxy" {
  for_each      = local.model_proxy_functions
  function_name = local.model_proxy_names[each.key]
  description   = "ScholarChain ${each.key} proxy to ${each.value.vendor} (model-proxy contract v1)."
  role          = aws_iam_role.model_proxy[each.key].arn
  runtime       = "python3.12"
  architectures = ["arm64"]
  handler       = each.value.handler
  memory_size   = 256
  timeout       = 60
  # The default is 2. The course configuration uses the shared pool (-1) under contract v1.2.
  reserved_concurrent_executions = var.model_proxy_reserved_concurrency
  package_type                   = "Zip"
  filename                       = local.model_proxy_package
  source_code_hash               = fileexists(local.model_proxy_package) ? filebase64sha256(local.model_proxy_package) : null
  publish                        = false
  # No vpc_config: the function runs in the Lambda-managed network, which has internet access.
  environment {
    variables = merge({ PROVIDER_SECRET_ARN = aws_secretsmanager_secret.model[each.key].arn }, each.value.env)
  }
  depends_on = [aws_cloudwatch_log_group.model_proxy, aws_iam_role_policy.model_proxy]
  lifecycle {
    precondition {
      condition     = fileexists(local.model_proxy_package)
      error_message = "Build the proxy package first (scripts/package.sh writes target/model-proxy/scholarchain-model-proxy.zip), or set model_proxy_package."
    }
  }
}
