resource "aws_vpc" "main" {
  cidr_block           = "10.42.0.0/16"
  enable_dns_support   = true
  enable_dns_hostnames = true
  tags                 = { Name = local.name }
}

locals {
  subnets = merge([
    for tier, base in { app = 16, data = 32 } : {
      for i, az in var.availability_zones : "${tier}-${i}" => {
        az   = az
        cidr = cidrsubnet(aws_vpc.main.cidr_block, 8, base + i)
        tier = tier
      }
    }
  ]...)
  app_subnets  = [for k, subnet in aws_subnet.main : subnet.id if local.subnets[k].tier == "app"]
  data_subnets = [for k, subnet in aws_subnet.main : subnet.id if local.subnets[k].tier == "data"]
}

resource "aws_subnet" "main" {
  for_each                = local.subnets
  vpc_id                  = aws_vpc.main.id
  availability_zone       = each.value.az
  cidr_block              = each.value.cidr
  map_public_ip_on_launch = false
  tags                    = merge({ Name = "${local.name}-${each.key}" }, each.value.tier == "app" ? { "for-use-with-amazon-emr-managed-policies" = "true" } : {})
}


resource "aws_route_table" "tier" {
  for_each = toset(["app", "data"])
  vpc_id   = aws_vpc.main.id
  tags     = { Name = "${local.name}-${each.key}" }
}

resource "aws_route_table_association" "tier" {
  for_each       = aws_subnet.main
  subnet_id      = each.value.id
  route_table_id = aws_route_table.tier[local.subnets[each.key].tier].id
}


resource "aws_vpc_endpoint" "gateway" {
  for_each          = toset(["s3", "dynamodb"])
  vpc_id            = aws_vpc.main.id
  service_name      = "com.amazonaws.${local.region}.${each.key}"
  vpc_endpoint_type = "Gateway"
  route_table_ids   = [aws_route_table.tier["app"].id, aws_route_table.tier["data"].id]
  policy            = each.key == "s3" ? local.s3_endpoint_policy : null
}

resource "aws_security_group" "role" {
  # endpoint-lambda exists only with the model proxy endpoint (model-proxy.tf).
  for_each    = setunion(toset(["gateway-link", "ingress", "query", "jobs", "read", "neptune", "snapshot", "emr-primary", "emr-core", "emr-service", "endpoint-runtime", "endpoint-models", "endpoint-kms"]), local.model_proxy_endpoint_enabled ? toset(["endpoint-lambda"]) : toset([]))
  name        = "${local.name}-${each.key}"
  description = "ScholarChain ${each.key} boundary"
  vpc_id      = aws_vpc.main.id
  tags        = startswith(each.key, "emr-") ? { "for-use-with-amazon-emr-managed-policies" = "true" } : {}
}


locals {
  connections = merge(
    var.enable_runtime ? { "gateway-link-ingress" = { from = "gateway-link", to = "ingress", port = 80 } } : {},
    { for role, port in local.roles : "ingress-${role}" => { from = "ingress", to = role, port = port } },
    { for role in keys(local.roles) : "${role}-neptune" => { from = role, to = "neptune", port = 8182 } },
    { for role in ["query", "jobs", "emr-primary", "emr-core"] : "${role}-snapshot" => { from = role, to = "snapshot", port = 2049 } },
    { for role in keys(local.roles) : "${role}-runtime-endpoints" => { from = role, to = "endpoint-runtime", port = 443 } if var.enable_runtime },
    { for role in ["query", "jobs"] : "${role}-model-endpoints" => { from = role, to = "endpoint-models", port = 443 } if var.enable_runtime },
    # Model proxy invoke path: the query and jobs services, and the snapshot loader (which runs in
    # the jobs security group, outputs.tf "loader"). The endpoint policy and IAM narrow it to the
    # query, jobs and loader task roles.
    { for role in ["query", "jobs"] : "${role}-lambda-endpoint" => { from = role, to = "endpoint-lambda", port = 443 } if local.model_proxy_endpoint_enabled },
    { for role in local.emr_nodes : "${role}-kms-endpoint" => { from = role, to = "endpoint-kms", port = 443 } if local.emr_enabled },
    { "emr-loader-neptune" = { from = "emr-primary", to = "neptune", port = 8182 } }
  )
}

resource "aws_vpc_security_group_ingress_rule" "role" {
  for_each                     = local.connections
  security_group_id            = aws_security_group.role[each.value.to].id
  referenced_security_group_id = aws_security_group.role[each.value.from].id
  description                  = "${each.value.from} to ${each.value.to}"
  ip_protocol                  = "tcp"
  from_port                    = each.value.port
  to_port                      = each.value.port
}

resource "aws_vpc_security_group_egress_rule" "role" {
  for_each                     = local.connections
  security_group_id            = aws_security_group.role[each.value.from].id
  referenced_security_group_id = aws_security_group.role[each.value.to].id
  description                  = "${each.value.from} to ${each.value.to}"
  ip_protocol                  = "tcp"
  from_port                    = each.value.port
  to_port                      = each.value.port
}

locals {
  endpoint_groups = merge(
    var.enable_runtime ? {
      "ecr.api"         = "endpoint-runtime"
      "ecr.dkr"         = "endpoint-runtime"
      logs              = "endpoint-runtime"
      secretsmanager    = "endpoint-runtime"
      "bedrock-runtime" = "endpoint-models"
      s3vectors         = "endpoint-models"
    } : {},
    local.model_proxy_endpoint_enabled ? { lambda = "endpoint-lambda" } : {},
    local.emr_enabled ? { kms = "endpoint-kms" } : {}
  )
  gateway_egress = {
    for pair in setproduct(
      setunion(var.enable_runtime ? toset(keys(local.roles)) : toset([]), local.emr_enabled ? local.emr_nodes : toset([]), var.enable_neptune ? toset(["neptune"]) : toset([])),
      toset(["s3", "dynamodb"])
    ) : "${pair[0]}-${pair[1]}" => { role = pair[0], endpoint = pair[1] }
    if pair[1] != "dynamodb" || contains(keys(local.roles), pair[0])
  }
  # The gateway endpoint also carries managed ECR image layers and EMR's private package/log traffic.
  s3_endpoint_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect   = "Allow", Principal = "*",
        Action   = ["s3:GetObject", "s3:PutObject", "s3:ListBucket", "s3:GetBucketLocation", "s3:DeleteObject", "s3:AbortMultipartUpload"],
        Resource = [local.bucket_arn, "${local.bucket_arn}/*"]
      },
      {
        Effect = "Allow", Principal = "*", Action = "s3:GetObject",
        Resource = [
          "arn:${local.partition}:s3:::prod-${local.region}-starport-layer-bucket/*",
          "arn:${local.partition}:s3:::al2023-repos-${local.region}-de612dc2/*",
          "arn:${local.partition}:s3:::repo.${local.region}.emr.amazonaws.com/*"
        ]
      },
      {
        Effect   = "Allow", Principal = "*", Action = ["s3:PutObject", "s3:AbortMultipartUpload"],
        Resource = "arn:${local.partition}:s3:::aws157-logs-prod/*"
      }
    ]
  })
}

resource "aws_vpc_endpoint" "interface" {
  for_each            = local.endpoint_groups
  vpc_id              = aws_vpc.main.id
  service_name        = "com.amazonaws.${local.region}.${each.key}"
  vpc_endpoint_type   = "Interface"
  private_dns_enabled = true
  # Cross-AZ clients can reach the single course endpoint; persistent uses one per AZ.
  subnet_ids         = local.protected ? local.app_subnets : [aws_subnet.main["app-0"].id]
  security_group_ids = [aws_security_group.role[each.value].id]
  # Only the Lambda endpoint carries a policy: InvokeFunction on the two proxy ARNs, by the query, jobs and loader task roles.
  policy = each.key == "lambda" ? local.lambda_endpoint_policy : null
}

resource "aws_vpc_security_group_egress_rule" "gateway" {
  for_each          = local.gateway_egress
  security_group_id = aws_security_group.role[each.value.role].id
  description       = "TLS to the regional ${each.value.endpoint} gateway"
  prefix_list_id    = aws_vpc_endpoint.gateway[each.value.endpoint].prefix_list_id
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
}

resource "aws_cloudwatch_log_group" "vpc_rejections" {
  name              = "/scholarchain/${var.environment}/vpc-rejected"
  retention_in_days = 7
}

resource "aws_iam_role" "vpc_rejections" {
  name = "${local.name}-vpc-rejected"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow", Action = "sts:AssumeRole", Principal = { Service = "vpc-flow-logs.amazonaws.com" }
      Condition = { StringEquals = { "aws:SourceAccount" = var.account_id } }
    }]
  })
}

resource "aws_iam_role_policy" "vpc_rejections" {
  name = "publish-rejected-flows"
  role = aws_iam_role.vpc_rejections.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect = "Allow", Action = ["logs:DescribeLogGroups"], Resource = "*"
      },
      {
        Effect   = "Allow", Action = ["logs:DescribeLogStreams", "logs:CreateLogStream", "logs:PutLogEvents"],
        Resource = [aws_cloudwatch_log_group.vpc_rejections.arn, "${aws_cloudwatch_log_group.vpc_rejections.arn}:log-stream:*"]
      }
    ]
  })
}

resource "aws_flow_log" "rejections" {
  iam_role_arn             = aws_iam_role.vpc_rejections.arn
  log_destination          = aws_cloudwatch_log_group.vpc_rejections.arn
  log_destination_type     = "cloud-watch-logs"
  traffic_type             = "REJECT"
  vpc_id                   = aws_vpc.main.id
  max_aggregation_interval = 600
  depends_on               = [aws_iam_role_policy.vpc_rejections]
}
