# Phase 12 verification

## Execution and ownership

The orchestrator archived the authorization and performed verification. The sole writer of `infra/terraform/**` and `scripts/**` was Codex `infra-engineer` run `phase12_infra`. Independent review was performed by the read-only Codex `code-reviewer` run `phase12_review`. Application modules and agent control files were outside the change set.

The delivery covers the Terraform provider and state foundation, two-AZ network with private service endpoints, scoped roles, versioned and protected S3 data zones, EMR Hadoop and Spark, operational DynamoDB and job-state GSI, Neptune with separate import and runtime roles, five native S3 Vectors indexes, three independently deployed ECS services, ECR repositories, workflow and dead-letter messaging, and budget and observability controls. OpenSearch and Glue are omitted because the accepted application uses neither. Six operator scripts cover planning, image publication and deployed-revision verification, rollback checks, smoke checks, bounded pipeline invocation, and reviewed cleanup inventory.

## Actual local execution

| Command or inspection | Result |
| --- | --- |
| Terraform 1.14.0 and Trivy 0.76.2 release-archive SHA-256 verification | Both matched the respective vendor checksum manifests. |
| `terraform -chdir=infra/terraform init -backend=false -lockfile=readonly -input=false -no-color` | Exit 0. AWS 6.74.0 reused from the verified plugin cache. The bootstrap download reported HashiCorp signing. |
| `terraform providers schema -json` against pinned provider | Exit 0. Native `aws_s3vectors_vector_bucket` and `aws_s3vectors_index` schema present. |
| `terraform -chdir=infra/terraform fmt -check -recursive -no-color` | Exit 0. |
| `terraform -chdir=infra/terraform validate -no-color` | Exit 0. The first draft exposed a heterogeneous IAM conditional type error, corrected by the infrastructure owner before final validation. |
| `terraform -chdir=infra/terraform test -no-color` | Exit 0. Three mock-provider, plan-only cases passed, zero failed. Cases: `bounded_default`, `enabled_course`, `retained_course_graph`. |
| `bash -n` | Exit 0 for all nine scripts, including the shared helper and two EMR scripts. |
| `git diff --check` and ownership/whitespace scan including untracked files | Exit 0, confined to authorized infrastructure, operational scripts and phase evidence. |
| `trivy config --skip-check-update --tf-vars <synthetic-enabled-course.tfvars> infra/terraform` | Exit 0 using embedded checks. Report contained **0 Critical, 4 High, 1 Medium, 19 Low**. |
| `trivy fs --scanners secret infra` and `trivy fs --scanners secret scripts` | Both exit 0, zero reported secret findings. |

Terraform local plugin IPC required execution outside the host sandbox. The backend remained disabled and mock-provider tests contained only `command = plan`. They used synthetic account, ARN, run and image identifiers. The tests did not create a live plan or AWS infrastructure. No Terraform apply, state mutation, AWS CLI invocation, operational script execution, or billable action occurred.

## Scanner dispositions to review with the authenticated plan

| Level | Check | Observed control or residual finding |
| --- | --- | --- |
| High | AWS-0053 | The only public endpoint is the intended HTTPS ALB. Ingress is CIDR-allowlisted. ECS tasks and Neptune remain private. |
| High | AWS-0128, AWS-0132, AWS-0015 | Neptune storage and S3 use service-managed server-side encryption. CloudTrail uses service/default encryption for delivery instead of a dedicated customer-managed key. These are explicit managed-encryption choices for human plan review. |
| Medium | AWS-0014 | The project vector audit trail is scoped to `us-east-1`. It does not cover other projects or regions. |
| Low | AWS-0017, AWS-0025, AWS-0033 | CloudWatch Logs, DynamoDB and ECR use service/default encryption. Dedicated customer-managed keys remain a reviewed deployment choice. |
| Low | AWS-0089, AWS-0163, AWS-0034 | S3 request logging and enhanced ECS Container Insights are absent. Project metrics, CloudTrail vector audit, and seven-day VPC rejection logs are present. |

The initial enabled scan flagged unrestricted destination egress. The owner replaced it with private endpoints and role-scoped rules. The final report contains no critical findings or secret hits.

## Pending plan and live evidence

An approved designated-account read-only identity and initialized remote-state binding were unavailable. There is no authenticated plan or signature, so real add/change/destroy counts, actual IAM diffs, stateful replacements, AWS-side quota and service constraints and account-level cost cannot be reported. A credentialed plan must expose the full plan and its counts and explain each replacement before any apply. See [backend, prerequisites and cost review](backend-and-cost.md). No Phase 13 work was started.

## Final Spark staging repair

Static inspection found that Spark A1 used an authority-free HDFS staging URI while selecting `file:///` as the Spark Hadoop default for shared EFS data. The infrastructure owner changed the script to read the EMR Hadoop default filesystem, require an explicit HDFS authority and use it for YARN staging. The owner reported five local authority probes passing. The orchestrator independently reran `bash -n infra/terraform/emr-pipeline.sh` and the infrastructure secret scan, both exit 0 with zero secret findings. No Terraform file changed in this repair. Live EMR/YARN execution remains unverified.
