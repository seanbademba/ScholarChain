locals {
  kms_account        = "arn:${local.partition}:iam::${var.account_id}:root"
  pipeline_event_arn = "arn:${local.partition}:events:${local.region}:${var.account_id}:rule/${local.name}-pipeline-terminal"
  pipeline_queue_arns = [
    "arn:${local.partition}:sqs:${local.region}:${var.account_id}:${local.name}-pipeline-events",
    "arn:${local.partition}:sqs:${local.region}:${var.account_id}:${local.name}-pipeline-dead-letter"
  ]
  # Delegates key administration through same-account IAM without granting audit decrypt.
  kms_administration = [
    "kms:DescribeKey", "kms:GetKeyPolicy", "kms:PutKeyPolicy",
    "kms:GetKeyRotationStatus", "kms:EnableKeyRotation", "kms:DisableKeyRotation",
    "kms:ListResourceTags", "kms:TagResource", "kms:UntagResource",
    "kms:UpdateKeyDescription", "kms:ListGrants", "kms:RevokeGrant",
    "kms:ScheduleKeyDeletion", "kms:CancelKeyDeletion", "kms:EnableKey", "kms:DisableKey"
  ]
}

resource "aws_secretsmanager_secret" "runtime" {
  for_each                = toset(["principals", "cursor-key"])
  name                    = "${local.name}/runtime/${each.key}"
  description             = "ScholarChain service credential record populated through a separate authorized process."
  recovery_window_in_days = local.protected ? 30 : 7
  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_kms_key" "pipeline" {
  description              = "ScholarChain bounded EMR disks and EventBridge pipeline SQS encryption"
  key_usage                = "ENCRYPT_DECRYPT"
  customer_master_key_spec = "SYMMETRIC_DEFAULT"
  enable_key_rotation      = true
  deletion_window_in_days  = 30
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid    = "DelegateKeyAdministration", Effect = "Allow", Principal = { AWS = local.kms_account },
        Action = local.kms_administration, Resource = "*"
      },
      {
        Sid    = "EmrNodeEncryption", Effect = "Allow", Principal = { AWS = aws_iam_role.emr_node.arn },
        Action = ["kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKey", "kms:DescribeKey"], Resource = "*"
      },
      {
        Sid = "EmrServiceDiskEncryption", Effect = "Allow", Principal = { AWS = aws_iam_role.emr_service.arn },
        Action = [
          "kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKeyWithoutPlaintext",
          "kms:DescribeKey", "kms:ReEncryptFrom", "kms:ReEncryptTo"
        ], Resource = "*"
      },
      {
        Sid       = "EmrServiceVolumeGrants", Effect = "Allow", Principal = { AWS = aws_iam_role.emr_service.arn },
        Action    = ["kms:CreateGrant"], Resource = "*",
        Condition = { Bool = { "kms:GrantIsForAWSResource" = "true" } }
      },
      {
        Sid       = "PipelineEventRule", Effect = "Allow", Principal = { Service = "events.amazonaws.com" },
        Action    = ["kms:GenerateDataKey", "kms:Decrypt"], Resource = "*",
        Condition = { ArnEquals = { "aws:SourceArn" = local.pipeline_event_arn } }
      },
      {
        # Authorize later same-account IAM readers only through SQS and only for these queues.
        Sid    = "DelegateProjectQueueRead", Effect = "Allow", Principal = { AWS = local.kms_account },
        Action = ["kms:Decrypt"], Resource = "*",
        Condition = {
          StringEquals = {
            "kms:ViaService"                          = "sqs.${local.region}.amazonaws.com"
            "kms:EncryptionContext:aws:sqs:queue-arn" = local.pipeline_queue_arns
          }
        }
      }
    ]
  })
  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_kms_key" "vector_audit" {
  description              = "ScholarChain vector audit trail encryption"
  key_usage                = "ENCRYPT_DECRYPT"
  customer_master_key_spec = "SYMMETRIC_DEFAULT"
  enable_key_rotation      = true
  deletion_window_in_days  = 30
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid    = "DelegateKeyAdministration", Effect = "Allow", Principal = { AWS = local.kms_account },
        Action = local.kms_administration, Resource = "*"
      },
      {
        Sid    = "EncryptOnlyThisTrail", Effect = "Allow", Principal = { Service = "cloudtrail.amazonaws.com" },
        Action = ["kms:GenerateDataKey*"], Resource = "*",
        Condition = {
          ArnEquals    = { "aws:SourceArn" = local.vector_trail_arn }
          StringEquals = { "kms:EncryptionContext:aws:cloudtrail:arn" = local.vector_trail_arn }
        }
      },
      {
        Sid       = "DescribeForThisTrail", Effect = "Allow", Principal = { Service = "cloudtrail.amazonaws.com" },
        Action    = ["kms:DescribeKey"], Resource = "*",
        Condition = { ArnEquals = { "aws:SourceArn" = local.vector_trail_arn } }
      },
      {
        # Readers still need an IAM grant to this key and GetObject on the vector-audit prefix.
        Sid       = "DelegateScopedAuditDecrypt", Effect = "Allow", Principal = { AWS = local.kms_account },
        Action    = ["kms:Decrypt"], Resource = "*",
        Condition = { StringEquals = { "kms:EncryptionContext:aws:cloudtrail:arn" = local.vector_trail_arn } }
      },
      {
        Sid       = "DenyDecryptOutsideAuditContext", Effect = "Deny", Principal = "*",
        Action    = ["kms:Decrypt"], Resource = "*",
        Condition = { StringNotEqualsIfExists = { "kms:EncryptionContext:aws:cloudtrail:arn" = local.vector_trail_arn } }
      },
      {
        Sid       = "DenyCrossAccountDecrypt", Effect = "Deny", Principal = "*",
        Action    = ["kms:Decrypt"], Resource = "*",
        Condition = { StringNotEqualsIfExists = { "aws:PrincipalAccount" = var.account_id } }
      }
    ]
  })
  lifecycle {
    prevent_destroy = true
  }
}
