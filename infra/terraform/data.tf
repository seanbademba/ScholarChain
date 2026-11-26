resource "aws_s3_bucket" "lake" {
  bucket        = local.bucket_name
  force_destroy = false
  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_s3_bucket_public_access_block" "lake" {
  bucket                  = aws_s3_bucket.lake.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_ownership_controls" "lake" {
  bucket = aws_s3_bucket.lake.id
  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_versioning" "lake" {
  bucket = aws_s3_bucket.lake.id
  versioning_configuration {
    status = "Enabled"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "lake" {
  bucket = aws_s3_bucket.lake.id
  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_policy" "lake" {
  bucket = aws_s3_bucket.lake.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = concat([{
      Sid       = "DenyPlaintext"
      Effect    = "Deny"
      Principal = "*"
      Action    = "s3:*"
      Resource  = [local.bucket_arn, "${local.bucket_arn}/*"]
      Condition = { Bool = { "aws:SecureTransport" = "false", "aws:PrincipalIsAWSService" = "false" } }
      }], [for statement in [
      {
        Effect    = "Allow", Principal = { Service = "cloudtrail.amazonaws.com" },
        Action    = "s3:GetBucketAcl", Resource = local.bucket_arn,
        Condition = { StringEquals = { "aws:SourceArn" = local.vector_trail_arn } }
      },
      {
        Effect    = "Allow", Principal = { Service = "cloudtrail.amazonaws.com" },
        Action    = "s3:PutObject", Resource = "${local.bucket_arn}/logs/vector-audit/AWSLogs/${var.account_id}/*",
        Condition = { StringEquals = { "aws:SourceArn" = local.vector_trail_arn, "s3:x-amz-acl" = "bucket-owner-full-control" } }
      }
    ] : statement if var.enable_runtime])
  })
  depends_on = [aws_s3_bucket_public_access_block.lake]
}

resource "aws_s3_bucket_lifecycle_configuration" "lake" {
  bucket = aws_s3_bucket.lake.id
  rule {
    id     = "abort-incomplete-uploads"
    status = "Enabled"
    filter {}
    abort_incomplete_multipart_upload {
      days_after_initiation = 7
    }
  }
  rule {
    id     = "operational-log-retention"
    status = "Enabled"
    filter {
      prefix = "logs/"
    }
    expiration {
      days = 30
    }
    noncurrent_version_expiration {
      noncurrent_days = 30
    }
  }
  depends_on = [aws_s3_bucket_versioning.lake]
}

resource "aws_dynamodb_table" "operational" {
  for_each                    = local.table_names
  name                        = "${local.name}-${each.key}"
  billing_mode                = "PAY_PER_REQUEST"
  hash_key                    = "pk"
  range_key                   = "sk"
  deletion_protection_enabled = local.protected
  attribute {
    name = "pk"
    type = "S"
  }
  attribute {
    name = "sk"
    type = "S"
  }
  on_demand_throughput {
    max_read_request_units  = 100
    max_write_request_units = 50
  }
  point_in_time_recovery {
    enabled = true
  }
  dynamic "ttl" {
    for_each = each.key == "EntityLinkCache" ? [1] : []
    content {
      attribute_name = "expiresAt"
      enabled        = true
    }
  }
}

resource "aws_dynamodb_table" "service_state" {
  name                        = "${local.name}-ServiceState"
  billing_mode                = "PAY_PER_REQUEST"
  hash_key                    = "id"
  deletion_protection_enabled = local.protected
  attribute {
    name = "id"
    type = "S"
  }
  attribute {
    name = "workShard"
    type = "S"
  }
  attribute {
    name = "dueEpochMillis"
    type = "N"
  }
  on_demand_throughput {
    max_read_request_units  = 100
    max_write_request_units = 50
  }
  point_in_time_recovery {
    enabled = true
  }
  global_secondary_index {
    name            = local.due_index
    projection_type = "ALL"
    key_schema {
      attribute_name = "workShard"
      key_type       = "HASH"
    }
    key_schema {
      attribute_name = "dueEpochMillis"
      key_type       = "RANGE"
    }
    on_demand_throughput {
      max_read_request_units  = 100
      max_write_request_units = 50
    }
  }
}

resource "aws_s3vectors_vector_bucket" "semantic" {
  vector_bucket_name = "${local.name}-${var.account_id}-vectors"
  force_destroy      = false
  encryption_configuration {
    sse_type = "AES256"
  }
  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_s3vectors_index" "semantic" {
  for_each           = local.vector_indexes
  index_name         = each.key
  vector_bucket_name = aws_s3vectors_vector_bucket.semantic.vector_bucket_name
  data_type          = "float32"
  dimension          = var.embedding_dimension
  distance_metric    = "cosine"
  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_neptune_subnet_group" "graph" {
  name       = local.name
  subnet_ids = local.data_subnets
}

resource "aws_neptune_parameter_group" "graph" {
  name   = "${local.name}-instance"
  family = "neptune1.4"
}

resource "aws_neptune_cluster_parameter_group" "graph" {
  name   = "${local.name}-cluster"
  family = "neptune1.4"
  parameter {
    name  = "neptune_enable_audit_log"
    value = "1"
  }
}

resource "aws_cloudwatch_log_group" "neptune" {
  count             = var.enable_neptune ? 1 : 0
  name              = "/aws/neptune/${local.name}/audit"
  retention_in_days = 7
}

resource "aws_neptune_cluster" "graph" {
  count                                = var.enable_neptune ? 1 : 0
  cluster_identifier                   = local.name
  engine                               = "neptune"
  engine_version                       = "1.4.5.0"
  neptune_subnet_group_name            = aws_neptune_subnet_group.graph.name
  neptune_cluster_parameter_group_name = aws_neptune_cluster_parameter_group.graph.name
  vpc_security_group_ids               = [aws_security_group.role["neptune"].id]
  iam_database_authentication_enabled  = true
  iam_roles                            = [aws_iam_role.neptune_import.arn]
  storage_encrypted                    = true
  backup_retention_period              = local.protected ? 7 : 1
  deletion_protection                  = local.protected
  skip_final_snapshot                  = !local.protected
  final_snapshot_identifier            = local.protected ? "${local.name}-final" : null
  enable_cloudwatch_logs_exports       = ["audit"]
  apply_immediately                    = false
  depends_on                           = [aws_cloudwatch_log_group.neptune]
}

resource "aws_neptune_cluster_instance" "graph" {
  count                        = var.enable_neptune && var.enable_neptune_writer ? 1 : 0
  identifier                   = "${local.name}-writer"
  cluster_identifier           = aws_neptune_cluster.graph[0].id
  instance_class               = "db.t4g.medium"
  engine                       = "neptune"
  neptune_subnet_group_name    = aws_neptune_subnet_group.graph.name
  neptune_parameter_group_name = aws_neptune_parameter_group.graph.name
  publicly_accessible          = false
}

resource "aws_s3vectors_vector_bucket_policy" "semantic" {
  vector_bucket_arn = aws_s3vectors_vector_bucket.semantic.vector_bucket_arn
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid       = "DenyCrossAccountAccess"
      Effect    = "Deny"
      Principal = "*"
      Action    = "s3vectors:*"
      Resource  = [aws_s3vectors_vector_bucket.semantic.vector_bucket_arn, "${aws_s3vectors_vector_bucket.semantic.vector_bucket_arn}/index/*"]
      Condition = {
        StringNotEquals = { "aws:PrincipalAccount" = var.account_id }
        Bool            = { "aws:PrincipalIsAWSService" = "false" }
      }
    }]
  })
}
