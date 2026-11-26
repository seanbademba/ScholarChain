variable "account_id" {
  type        = string
  description = "Designated course AWS account ID. Keeps the provider from operating in another account."
  validation {
    condition     = can(regex("^[0-9]{12}$", var.account_id))
    error_message = "Supply a 12-digit AWS account ID."
  }
}

variable "environment" {
  type        = string
  default     = "course"
  description = "Course is explicitly ephemeral; persistent enables service deletion protection."
  validation {
    condition     = contains(["course", "persistent"], var.environment)
    error_message = "Environment must be course or persistent."
  }
}

variable "availability_zones" {
  type        = list(string)
  default     = ["us-east-1a", "us-east-1b"]
  description = "Two distinct us-east-1 AZ names available in the designated account."
  validation {
    condition     = length(distinct(var.availability_zones)) == 2 && length(var.availability_zones) == 2 && alltrue([for az in var.availability_zones : can(regex("^us-east-1[a-f]$", az))])
    error_message = "Select exactly two distinct us-east-1 availability zones."
  }
}

variable "budget_alert_email" {
  type        = string
  default     = null
  nullable    = true
  description = "Optional confirmed budget recipient. Activate Project as an AWS billing cost allocation tag first."
}

variable "budget_start" {
  type        = string
  default     = "2026-11-01_00:00"
  description = "Cumulative AWS Budgets custom interval start in UTC, covering project charges."
}

variable "budget_end" {
  type        = string
  default     = "2026-12-01_03:00"
  description = "Cumulative budget interval end in UTC. Review all account charges before provisioning."
}

variable "enable_neptune" {
  type        = bool
  default     = false
  description = "Creates and runs one bounded paid Neptune writer."
}

variable "enable_runtime" {
  type        = bool
  default     = false
  description = "Creates HTTPS ingress, EFS snapshot mount targets, and three low-capacity services."
}

variable "enable_emr" {
  type        = bool
  default     = false
  description = "Creates one bounded Hadoop/Spark cluster for a reviewed, bounded run."
}

variable "artifact_revision" {
  type        = string
  default     = ""
  description = "Full Git SHA of immutable runtime service images."
  validation {
    condition     = var.artifact_revision == "" || can(regex("^[a-f0-9]{40}$", var.artifact_revision))
    error_message = "Artifact revision must be a full lowercase Git SHA."
  }
}

variable "runtime" {
  description = "Non-secret runtime values and external credential record ARNs. Snapshot data must be staged through the writer access point before service scale-up."
  type = object({
    certificate_arn    = string
    inbound_cidrs      = set(string)
    principals_arn     = string
    cursor_key_arn     = string
    graph_run_id       = string
    entity_run_id      = string
    window_start       = number
    window_end         = number
    embedding_revision = string
  })
  default  = null
  nullable = true
  validation {
    condition = var.runtime == null ? true : (
      length(var.runtime.inbound_cidrs) > 0 && alltrue([
        for cidr in var.runtime.inbound_cidrs : can(cidrnetmask(cidr)) && try(tonumber(split("/", cidr)[1]) >= 16, false)
      ]) && can(regex("^arn:aws:acm:us-east-1:[0-9]{12}:certificate/", var.runtime.certificate_arn)) &&
      alltrue([for arn in [var.runtime.principals_arn, var.runtime.cursor_key_arn] : can(regex("^arn:aws:secretsmanager:us-east-1:[0-9]{12}:secret:[a-zA-Z0-9/_+=.@-]+$", arn))]) &&
      var.runtime.window_start >= 1000 && var.runtime.window_end <= 2100 && var.runtime.window_start <= var.runtime.window_end &&
      can(regex("^run:v1:[a-f0-9]{64}$", var.runtime.graph_run_id)) &&
      can(regex("^run:v1:[a-f0-9]{64}$", var.runtime.entity_run_id)) &&
      can(regex("^[a-zA-Z0-9._-]{1,96}$", var.runtime.embedding_revision))
    )
    error_message = "Use scoped IPv4 ingress, us-east-1 certificate and record ARNs, and valid snapshot settings."
  }
}

variable "enable_neptune_writer" {
  type        = bool
  default     = true
  description = "Keep a single writer while Neptune is active. Course teardown may remove the writer while retaining the cluster."
}

variable "service_desired_counts" {
  type = object({
    query = number
    jobs  = number
    read  = number
  })
  default     = { query = 0, jobs = 0, read = 0 }
  description = "Independently stage each service at zero, or run one task for that role in the bounded demo."
  validation {
    condition     = alltrue([for desired in values(var.service_desired_counts) : contains([0, 1], desired)])
    error_message = "Set at most one task per service."
  }
}

variable "embedding_dimension" {
  type        = number
  default     = 256
  description = "Titan V2 embedding dimension, shared by all five immutable S3 Vectors indexes."
  validation {
    condition     = contains([256, 512, 1024], var.embedding_dimension)
    error_message = "Titan V2 supports 256, 512, or 1024 dimensions."
  }
}

variable "synthesis_model_id" {
  type        = string
  default     = "amazon.nova-micro-v1:0"
  description = "Approved direct Bedrock foundation model in us-east-1."
  validation {
    condition     = can(regex("^[a-z0-9][a-z0-9._-]+:[0-9]+$", var.synthesis_model_id))
    error_message = "Use a specific direct Bedrock foundation model ID."
  }
}

variable "loader_operator_arn" {
  type        = string
  default     = null
  nullable    = true
  description = "Optional exact same-account IAM role ARN allowed to assume the data-loader role."
  validation {
    condition     = var.loader_operator_arn == null ? true : can(regex("^arn:aws:iam::[0-9]{12}:role/[a-zA-Z0-9+=,.@_/-]+$", var.loader_operator_arn))
    error_message = "Use a specific IAM role ARN."
  }
}

variable "emr" {
  type = object({
    revision     = string
    kms_key_arn  = string
    spark_sha512 = string
  })
  default     = null
  nullable    = true
  description = "Pinned EMR Git SHA, external same-account KMS key for EMR EBS and EventBridge/SQS, and the verified Spark 3.5.8 Scala 2.13 archive SHA-512."
  validation {
    condition = var.emr == null ? true : (
      can(regex("^[a-f0-9]{40}$", var.emr.revision)) &&
      can(regex("^arn:aws:kms:us-east-1:[0-9]{12}:key/[a-zA-Z0-9-]+$", var.emr.kms_key_arn)) &&
      can(regex("^[a-f0-9]{128}$", var.emr.spark_sha512))
    )
    error_message = "Use a Git SHA, a specific us-east-1 KMS key ARN, and a lowercase SHA-512 checksum."
  }
}

variable "alarm_key_arn" {
  type        = string
  default     = null
  nullable    = true
  description = "Optional same-account SNS KMS key with an explicit CloudWatch grant. Without this, alarms remain visible in CloudWatch and billing alerts use AWS Budgets email."
  validation {
    condition     = var.alarm_key_arn == null ? true : can(regex("^arn:aws:kms:us-east-1:[0-9]{12}:key/[a-zA-Z0-9-]+$", var.alarm_key_arn))
    error_message = "Use a specific us-east-1 KMS key ARN."
  }
}

variable "deployment_operator_arn" {
  type        = string
  default     = null
  nullable    = true
  description = "Optional same-account operator principal for the release and bounded-workflow roles."
  validation {
    condition     = var.deployment_operator_arn == null ? true : can(regex("^arn:aws:iam::[0-9]{12}:role/[a-zA-Z0-9+=,.@_/-]+$", var.deployment_operator_arn))
    error_message = "Use a specific IAM role ARN."
  }
}
