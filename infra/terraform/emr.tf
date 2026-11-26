locals {
  emr_enabled  = var.enable_emr && var.emr != null
  release_root = "s3://${local.bucket_name}/artifacts/${try(var.emr.revision, "disabled")}/emr"
  emr_nodes    = toset(["emr-primary", "emr-core"])
  emr_control = {
    "manager-primary" = { from = "emr-service", to = "emr-primary", port = 8443 }
    "manager-core"    = { from = "emr-service", to = "emr-core", port = 8443 }
    "primary-manager" = { from = "emr-primary", to = "emr-service", port = 9443 }
  }
  emr_peer_links = {
    for pair in setproduct(local.emr_nodes, local.emr_nodes) : "${pair[0]}-${pair[1]}" => { from = pair[0], to = pair[1] }
  }
}

resource "aws_vpc_security_group_ingress_rule" "emr_manager" {
  for_each                     = var.enable_emr ? local.emr_control : {}
  security_group_id            = aws_security_group.role[each.value.to].id
  referenced_security_group_id = aws_security_group.role[each.value.from].id
  description                  = "${each.value.from} to ${each.value.to}"
  ip_protocol                  = "tcp"
  from_port                    = each.value.port
  to_port                      = each.value.port
}

resource "aws_vpc_security_group_egress_rule" "emr_manager" {
  for_each                     = var.enable_emr ? local.emr_control : {}
  security_group_id            = aws_security_group.role[each.value.from].id
  referenced_security_group_id = aws_security_group.role[each.value.to].id
  description                  = "${each.value.from} to ${each.value.to}"
  ip_protocol                  = "tcp"
  from_port                    = each.value.port
  to_port                      = each.value.port
}

resource "aws_vpc_security_group_ingress_rule" "emr_peers" {
  for_each                     = var.enable_emr ? local.emr_peer_links : {}
  description                  = "Private peer traffic on dynamic Hadoop and YARN ports"
  security_group_id            = aws_security_group.role[each.value.to].id
  referenced_security_group_id = aws_security_group.role[each.value.from].id
  ip_protocol                  = "-1"
}

resource "aws_vpc_security_group_egress_rule" "emr_peers" {
  for_each                     = var.enable_emr ? local.emr_peer_links : {}
  description                  = "Private peer traffic on dynamic Hadoop and YARN ports"
  security_group_id            = aws_security_group.role[each.value.from].id
  referenced_security_group_id = aws_security_group.role[each.value.to].id
  ip_protocol                  = "-1"
}

resource "aws_iam_role" "emr_service" {
  name = "${local.name}-emr-service"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow", Action = "sts:AssumeRole", Principal = { Service = "elasticmapreduce.amazonaws.com" }
      Condition = { StringEquals = { "aws:SourceAccount" = var.account_id } }
    }]
  })
}

# The AWS v2 policy constrains provisioning to EMR-tagged resources. This supplemental
# grant names the project instance profile's role rather than EMR's default profile.
resource "aws_iam_role_policy_attachment" "emr_service" {
  role       = aws_iam_role.emr_service.name
  policy_arn = "arn:${local.partition}:iam::aws:policy/service-role/AmazonEMRServicePolicy_v2"
}

resource "aws_iam_role_policy" "emr_pass_node" {
  name = "pass-project-node-role"
  role = aws_iam_role.emr_service.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow", Action = "iam:PassRole", Resource = aws_iam_role.emr_node.arn
      Condition = { StringEquals = { "iam:PassedToService" = "ec2.amazonaws.com" } }
    }]
  })
}

resource "aws_iam_role" "emr_node" {
  name = "${local.name}-emr-node"
  assume_role_policy = jsonencode({
    Version   = "2012-10-17"
    Statement = [{ Effect = "Allow", Action = "sts:AssumeRole", Principal = { Service = "ec2.amazonaws.com" } }]
  })
}

resource "aws_iam_instance_profile" "emr" {
  name = "${local.name}-emr"
  role = aws_iam_role.emr_node.name
}

resource "aws_iam_role_policy" "emr_node" {
  count = local.emr_enabled ? 1 : 0
  name  = "read-inputs-write-run-outputs"
  role  = aws_iam_role.emr_node.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = concat([
      {
        Effect    = "Allow", Action = ["s3:ListBucket"], Resource = local.bucket_arn,
        Condition = { StringLike = { "s3:prefix" = ["raw/bounded/*", "curated/phase12/*", "graph/phase12/*", "artifacts/${var.emr.revision}/emr/*", "logs/emr/*"] } }
      },
      { Effect = "Allow", Action = ["s3:GetBucketLocation"], Resource = local.bucket_arn },
      {
        Effect   = "Allow", Action = ["s3:GetObject"],
        Resource = ["${local.bucket_arn}/raw/bounded/*", "${local.bucket_arn}/artifacts/${var.emr.revision}/emr/*"]
      },
      {
        Effect   = "Allow", Action = ["s3:GetObject", "s3:PutObject", "s3:AbortMultipartUpload"],
        Resource = ["${local.bucket_arn}/curated/phase12/*", "${local.bucket_arn}/graph/phase12/*", "${local.bucket_arn}/logs/emr/*"]
      },
      {
        # Hadoop's established promotion protocol removes its own staging objects only in this run area.
        Effect = "Allow", Action = ["s3:DeleteObject"], Resource = "${local.bucket_arn}/curated/phase12/*"
      },
      {
        Effect   = "Allow", Action = ["kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKey", "kms:DescribeKey"],
        Resource = var.emr.kms_key_arn
      }
      ], [{
        Effect    = "Allow", Action = ["elasticfilesystem:ClientMount", "elasticfilesystem:ClientWrite"],
        Resource  = aws_efs_file_system.snapshot.arn,
        Condition = { StringEquals = { "elasticfilesystem:AccessPointArn" = aws_efs_access_point.snapshot.arn } }
    }])
  })
}

resource "aws_emr_security_configuration" "pipeline" {
  count = local.emr_enabled ? 1 : 0
  name  = local.name
  configuration = jsonencode({
    EncryptionConfiguration = {
      EnableAtRestEncryption    = true
      EnableInTransitEncryption = true
      InTransitEncryptionConfiguration = {
        TLSCertificateConfiguration = {
          CertificateProviderType = "PEM"
          S3Object                = "${local.release_root}/emr-tls.zip"
        }
      }
      AtRestEncryptionConfiguration = {
        S3EncryptionConfiguration = { EncryptionMode = "SSE-S3" }
        LocalDiskEncryptionConfiguration = {
          EnableEbsEncryption = true, EncryptionKeyProviderType = "AwsKms", AwsKmsKey = var.emr.kms_key_arn
        }
      }
    }
    InstanceMetadataServiceConfiguration = {
      MinimumInstanceMetadataServiceVersion = 2
      HttpPutResponseHopLimit               = 1
    }
  })
}

resource "aws_emr_cluster" "pipeline" {
  count                             = local.emr_enabled ? 1 : 0
  name                              = local.name
  release_label                     = "emr-7.14.0"
  applications                      = ["Hadoop", "Spark"]
  service_role                      = aws_iam_role.emr_service.arn
  security_configuration            = aws_emr_security_configuration.pipeline[0].name
  log_uri                           = "s3://${local.bucket_name}/logs/emr/"
  ebs_root_volume_size              = 32
  keep_job_flow_alive_when_no_steps = true
  termination_protection            = false
  step_concurrency_level            = 1
  scale_down_behavior               = "TERMINATE_AT_TASK_COMPLETION"
  auto_termination_policy {
    idle_timeout = 1800
  }
  ec2_attributes {
    subnet_id                         = aws_subnet.main["app-0"].id
    emr_managed_master_security_group = aws_security_group.role["emr-primary"].id
    emr_managed_slave_security_group  = aws_security_group.role["emr-core"].id
    service_access_security_group     = aws_security_group.role["emr-service"].id
    instance_profile                  = aws_iam_instance_profile.emr.arn
  }
  master_instance_group {
    instance_type = "m5.xlarge"
  }
  core_instance_group {
    instance_type  = "m5.xlarge"
    instance_count = 1
  }
  bootstrap_action {
    name = "A1 Spark 3.5.8 Scala 2.13"
    path = "${local.release_root}/emr-bootstrap.sh"
    args = [local.release_root, var.emr.spark_sha512, aws_efs_file_system.snapshot.id, aws_efs_access_point.snapshot.id]
  }
  tags       = { "for-use-with-amazon-emr-managed-policies" = "true" }
  depends_on = [aws_iam_role_policy_attachment.emr_service, aws_iam_role_policy.emr_pass_node, aws_iam_role_policy.emr_volume_key, aws_iam_role_policy.emr_node, aws_vpc_security_group_ingress_rule.emr_manager, aws_vpc_security_group_egress_rule.emr_manager, aws_vpc_security_group_ingress_rule.emr_peers, aws_vpc_security_group_egress_rule.emr_peers, aws_vpc_security_group_egress_rule.gateway, aws_vpc_endpoint.interface, aws_efs_mount_target.snapshot, aws_efs_file_system_policy.snapshot, aws_vpc_security_group_ingress_rule.role, aws_vpc_security_group_egress_rule.role]
  lifecycle {
    ignore_changes = [core_instance_group[0].instance_count]
    precondition {
      condition     = startswith(var.emr.kms_key_arn, "arn:aws:kms:us-east-1:${var.account_id}:key/")
      error_message = "Stage the approved release, and supply a same-account KMS key before enabling EMR."
    }
  }
}

resource "aws_emr_managed_scaling_policy" "pipeline" {
  count      = local.emr_enabled ? 1 : 0
  cluster_id = aws_emr_cluster.pipeline[0].id
  compute_limits {
    unit_type                       = "Instances"
    minimum_capacity_units          = 1
    maximum_capacity_units          = 3
    maximum_ondemand_capacity_units = 3
    maximum_core_capacity_units     = 3
  }
}

resource "terraform_data" "compute_guard" {
  input = var.environment
  lifecycle {
    precondition {
      condition     = !var.enable_emr || var.emr != null
      error_message = "EMR requires a KMS key ARN and the Spark A1 archive checksum."
    }
    precondition {
      condition     = !var.enable_runtime || var.runtime != null
      error_message = "Runtime requires explicit TLS, credential record, and snapshot configuration."
    }
    precondition {
      condition     = var.enable_runtime || alltrue([for desired in values(var.service_desired_counts) : desired == 0])
      error_message = "Disabled runtime must have zero tasks requested for every service."
    }
    precondition {
      condition     = !local.protected || !var.enable_neptune || var.enable_neptune_writer
      error_message = "A persistent Neptune cluster keeps its writer. The writer-only removal is for the ephemeral course environment."
    }
  }
}

resource "aws_iam_role_policy" "emr_volume_key" {
  count = local.emr_enabled ? 1 : 0
  name  = "use-approved-ebs-key"
  role  = aws_iam_role.emr_service.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect   = "Allow", Action = ["kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKeyWithoutPlaintext", "kms:DescribeKey", "kms:ReEncryptFrom", "kms:ReEncryptTo"],
        Resource = var.emr.kms_key_arn
      },
      {
        Effect    = "Allow", Action = "kms:CreateGrant", Resource = var.emr.kms_key_arn,
        Condition = { Bool = { "kms:GrantIsForAWSResource" = "true" } }
      }
    ]
  })
}
