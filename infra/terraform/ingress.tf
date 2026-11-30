locals {
  api_stage = "v1"
  # The public stage is already /v1, matching async Location and other root-relative links.
  api_routes = {
    health    = { method = "GET", path = "/healthz", role = "query", operational = true }
    ready     = { method = "GET", path = "/readyz", role = "query", operational = true }
    metrics   = { method = "GET", path = "/metrics", role = "query", operational = true }
    query     = { method = "POST", path = "/query", role = "query", operational = false }
    job       = { method = "GET", path = "/jobs/{id}", role = "jobs", operational = false }
    result    = { method = "GET", path = "/jobs/{id}/result", role = "jobs", operational = false }
    evidence  = { method = "GET", path = "/evidence/{id}", role = "read", operational = false }
    explain   = { method = "GET", path = "/explain/{id}", role = "read", operational = false }
    node      = { method = "GET", path = "/graph/nodes/{id}", role = "read", operational = false }
    neighbors = { method = "GET", path = "/graph/nodes/{id}/neighbors", role = "read", operational = false }
  }
}

resource "aws_apigatewayv2_vpc_link" "rest" {
  count              = var.enable_runtime ? 1 : 0
  name               = "${local.name}-rest"
  security_group_ids = [aws_security_group.role["gateway-link"].id]
  subnet_ids         = local.app_subnets
}

resource "aws_lb_listener_rule" "api" {
  for_each     = var.enable_runtime && var.runtime != null ? local.api_routes : {}
  listener_arn = aws_lb_listener.private_http[0].arn
  priority     = index(keys(local.api_routes), each.key) + 10
  action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.role[each.value.role].arn
  }
  condition {
    http_request_method {
      values = [each.value.method]
    }
  }
  condition {
    path_pattern {
      regex_values = ["^/(${local.api_stage}/)?${replace(trimprefix(each.value.path, "/"), "{id}", "[^/]+")}$"]
    }
  }
  # Handle either VPC-link path form without changing auth headers, payload, or query substring.
  transform {
    type = "url-rewrite"
    url_rewrite_config {
      rewrite {
        regex   = "^/(${local.api_stage}/)?(.*)$"
        replace = each.value.operational ? "/$2" : "/${local.api_stage}/$2"
      }
    }
  }
}

resource "aws_api_gateway_rest_api" "api" {
  count                        = var.enable_runtime && var.runtime != null ? 1 : 0
  name                         = local.name
  description                  = "CIDR-restricted Regional ScholarChain REST API"
  disable_execute_api_endpoint = false
  endpoint_access_mode         = "STRICT"
  security_policy              = "SecurityPolicy_TLS13_1_2_2021_06"
  fail_on_warnings             = true
  put_rest_api_mode            = "overwrite"
  endpoint_configuration {
    types = ["REGIONAL"]
  }
  body = jsonencode({
    swagger = "2.0"
    info    = { version = "1.0", title = local.name }
    schemes = ["https"]
    "x-amazon-apigateway-policy" = {
      Version = "2012-10-17"
      Statement = [
        {
          Effect    = "Deny", Principal = "*", Action = "execute-api:Invoke", Resource = "execute-api:/*"
          Condition = { NotIpAddress = { "aws:SourceIp" = sort(tolist(var.runtime.inbound_cidrs)) } }
        },
        {
          Effect    = "Allow", Principal = "*", Action = "execute-api:Invoke", Resource = "execute-api:/${local.api_stage}/*/*"
          Condition = { IpAddress = { "aws:SourceIp" = sort(tolist(var.runtime.inbound_cidrs)) } }
        }
      ]
    }
    paths = {
      for route in local.api_routes : route.path => {
        (lower(route.method)) = {
          parameters = strcontains(route.path, "{id}") ? [
            { name = "id", in = "path", required = true, type = "string" }
          ] : []
          responses = { default = { description = "ScholarChain service response" } }
          "x-amazon-apigateway-integration" = {
            type                = "http_proxy"
            httpMethod          = route.method
            uri                 = "http://${aws_lb.ingress[0].dns_name}${route.path}"
            integrationTarget   = aws_lb.ingress[0].arn
            connectionType      = "VPC_LINK"
            connectionId        = aws_apigatewayv2_vpc_link.rest[0].id
            timeoutInMillis     = 24000
            passthroughBehavior = "when_no_match"
            requestParameters = strcontains(route.path, "{id}") ? {
              "integration.request.path.id" = "method.request.path.id"
            } : {}
          }
        }
      }
    }
  })
  depends_on = [aws_lb_listener_rule.api, aws_vpc_security_group_ingress_rule.role, aws_vpc_security_group_egress_rule.role]
}

resource "aws_api_gateway_deployment" "api" {
  count       = var.enable_runtime && var.runtime != null ? 1 : 0
  rest_api_id = aws_api_gateway_rest_api.api[0].id
  triggers = {
    configuration = sha256(aws_api_gateway_rest_api.api[0].body)
  }
  lifecycle {
    create_before_destroy = true
  }
}

resource "aws_api_gateway_stage" "api" {
  count                 = var.enable_runtime && var.runtime != null ? 1 : 0
  rest_api_id           = aws_api_gateway_rest_api.api[0].id
  deployment_id         = aws_api_gateway_deployment.api[0].id
  stage_name            = local.api_stage
  cache_cluster_enabled = false
  xray_tracing_enabled  = false
}

resource "aws_api_gateway_method_settings" "api" {
  count       = var.enable_runtime && var.runtime != null ? 1 : 0
  rest_api_id = aws_api_gateway_rest_api.api[0].id
  stage_name  = aws_api_gateway_stage.api[0].stage_name
  method_path = "*/*"
  settings {
    logging_level          = "OFF"
    data_trace_enabled     = false
    caching_enabled        = false
    metrics_enabled        = false
    throttling_rate_limit  = 5
    throttling_burst_limit = 10
  }
}
