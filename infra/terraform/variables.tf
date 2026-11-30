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
  description = "Creates a Regional REST entry point, private integrations, and three low-capacity services."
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
  description = "Non-secret runtime values and approved source CIDRs. Snapshot data must be staged through the writer access point before service scale-up."
  type = object({
    inbound_cidrs      = set(string)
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
      length(var.runtime.inbound_cidrs) == 1 && alltrue([
        for cidr in var.runtime.inbound_cidrs : can(cidrnetmask(cidr)) && endswith(cidr, "/32")
      ]) &&
      var.runtime.window_start >= 1000 && var.runtime.window_end <= 2100 && var.runtime.window_start <= var.runtime.window_end &&
      can(regex("^run:v1:[a-f0-9]{64}$", var.runtime.graph_run_id)) &&
      can(regex("^run:v1:[a-f0-9]{64}$", var.runtime.entity_run_id)) &&
      can(regex("^[a-zA-Z0-9._-]{1,96}$", var.runtime.embedding_revision))
    )
    error_message = "Supply the one approved presenter IPv4 /32 and valid snapshot settings."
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

variable "loader_deadline_ms" {
  type        = number
  default     = 2700000
  description = "Overall deadline of one snapshot-loader run (LOAD_DEADLINE_MS). The operator script waits at most this plus 15 minutes. Raise it (for example to 5400000) only from a measured corpus and the account's applied Titan V2 quotas, recorded in the plan review."
  validation {
    condition     = var.loader_deadline_ms == floor(var.loader_deadline_ms) && var.loader_deadline_ms >= 60000 && var.loader_deadline_ms <= 7200000
    error_message = "The loader deadline must be a whole number of milliseconds from 60000 to 7200000."
  }
}

variable "loader_max_vectors" {
  type        = number
  default     = 10000
  description = "Snapshot-loader document and vector cap per run (LOAD_MAX_VECTORS); Titan V2 calls default to this plus 10% inside the loader. Values above 10000 need a loader build that accepts them."
  validation {
    condition     = var.loader_max_vectors == floor(var.loader_max_vectors) && var.loader_max_vectors >= 1 && var.loader_max_vectors <= 15000
    error_message = "The loader vector cap must be a whole number from 1 to 15000."
  }
}

variable "emr" {
  type = object({
    revision     = string
    spark_sha512 = string
  })
  default     = null
  nullable    = true
  description = "Pinned EMR Git SHA and verified Spark 3.5.8 Scala 2.13 archive SHA-512."
  validation {
    condition = var.emr == null ? true : (
      can(regex("^[a-f0-9]{40}$", var.emr.revision)) &&
      can(regex("^[a-f0-9]{128}$", var.emr.spark_sha512))
    )
    error_message = "Use a Git SHA and a lowercase SHA-512 checksum."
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

# ---- External model proxy (docs/agent-runs/phase-14/model-proxy-contract.md, v1) ------------------
# Bedrock stays the default provider. The switch creates two Lambda functions outside any VPC, one
# empty secret per function, and (with the runtime) one Lambda interface endpoint; ECS tasks invoke
# exact function ARNs privately. No function URL, public IP or NAT gateway is created.

variable "enable_external_model_proxy" {
  type        = bool
  default     = false
  description = "Creates the Voyage embedding and Anthropic synthesis proxy functions, their empty secrets and, with the runtime, the Lambda interface endpoint."
}

variable "model_proxy_package" {
  type        = string
  default     = "../../target/model-proxy/scholarchain-model-proxy.zip"
  description = "Proxy deployment zip built by scripts/package.sh (lambdas/model-proxy/build.sh). Absolute, or relative to infra/terraform; its SHA-256 is in target/package-manifest.json (modelProxy)."
  validation {
    condition     = can(regex("^[A-Za-z0-9._/-]+\\.zip$", var.model_proxy_package))
    error_message = "Use a plain .zip path without spaces or shell characters."
  }
}

variable "model_proxy_reserved_concurrency" {
  type        = number
  default     = 2
  description = "Reserved concurrency per proxy function (contract: 2), the Voyage and Anthropic spend bound. -1 removes the reservation, only for an account whose Lambda concurrency quota leaves fewer than 100 unreserved units, recorded in the plan review."
  validation {
    condition     = contains([-1, 1, 2], var.model_proxy_reserved_concurrency)
    error_message = "Reserve 1 or 2 executions per function, or -1 (no reservation) for a reduced-quota account."
  }
}

variable "embedding_provider" {
  type        = string
  default     = "bedrock"
  description = "EMBEDDING_PROVIDER for the services and loader: bedrock (Titan V2) or voyage-lambda (the embed proxy)."
  validation {
    condition     = contains(["bedrock", "voyage-lambda"], var.embedding_provider)
    error_message = "Use bedrock or voyage-lambda."
  }
  validation {
    condition     = var.embedding_provider == "bedrock" || (var.enable_external_model_proxy && var.embedding_dimension == 256)
    error_message = "voyage-lambda needs enable_external_model_proxy = true and embedding_dimension = 256."
  }
  validation {
    condition     = var.embedding_provider == "bedrock" || var.runtime == null ? true : var.runtime.embedding_revision == var.external_embedding_revision
    error_message = "With voyage-lambda, runtime.embedding_revision must equal external_embedding_revision, so Voyage vectors never share a revision with Titan ones."
  }
}

variable "synthesis_provider" {
  type        = string
  default     = "bedrock"
  description = "SYNTHESIS_PROVIDER for the services: bedrock (synthesis_model_id) or anthropic-lambda (the synthesize proxy)."
  validation {
    condition     = contains(["bedrock", "anthropic-lambda"], var.synthesis_provider)
    error_message = "Use bedrock or anthropic-lambda."
  }
  validation {
    condition     = var.synthesis_provider == "bedrock" || var.enable_external_model_proxy
    error_message = "anthropic-lambda needs enable_external_model_proxy = true."
  }
}

variable "external_embedding_model" {
  type        = string
  default     = "voyage-4-lite"
  description = "Voyage model: the embed proxy's ALLOWED_MODEL and EMBEDDING_MODEL under voyage-lambda."
  validation {
    condition     = can(regex("^[a-z0-9][a-z0-9.-]{1,63}$", var.external_embedding_model))
    error_message = "Use a plain model name."
  }
}

variable "external_embedding_revision" {
  type        = string
  default     = "voyage-4-lite-256-v1"
  description = "EMBEDDING_REVISION required under voyage-lambda (runtime.embedding_revision must equal it)."
  validation {
    condition     = can(regex("^[a-zA-Z0-9._-]{1,96}$", var.external_embedding_revision))
    error_message = "Use a plain revision name."
  }
}

variable "external_synthesis_model" {
  type        = string
  default     = "claude-haiku-5-5"
  description = "Anthropic model: the synthesize proxy's ALLOWED_MODEL and SYNTHESIS_MODEL under anthropic-lambda."
  validation {
    condition     = can(regex("^[a-z0-9][a-z0-9.-]{1,63}$", var.external_synthesis_model))
    error_message = "Use a plain model name."
  }
}
