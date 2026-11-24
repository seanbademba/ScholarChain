# AWS cost plan and resource inventory: $25 hard ceiling

Region: **us-east-1** (human decision, 2026-11-24). Ceiling: **$25 USD total, a ceiling, not a target**. **Nothing has been provisioned. No billable action happens without explicit human approval of a costed step.**

Price sources:
- **V** = verified on an official AWS page on 2026-11-24 (URLs below).
- **E** = estimate from general knowledge. It must be confirmed in the AWS Pricing Calculator or on the pricing page before the step is approved. E-figures are deliberately rounded up.

## 1. Minimum-acceptance architecture (what the README forces)

| Service | Mandatory? | Why (README) | Minimal configuration |
|---|---|---|---|
| S3 | Mandatory | Raw, curated and graph data; EMR input and output; artifacts | 1 bucket with prefixes, SSE-S3, public access blocked, lifecycle expiry |
| EMR on EC2 (Hadoop + Spark) | Mandatory | "Hadoop MapReduce on EMR", "distributed execution", elasticity | emr-7.14.0, 1 primary + 1 core, managed scaling min 2 / max 4, auto-terminate when idle |
| Neptune | Mandatory (zero-grade gate 5) | "Graph is loaded into Neptune" | Provisioned **db.t4g.medium**, single instance, no replicas, no deletion protection (course environment) |
| DynamoDB | Mandatory (gate 6) | Run ledger, query state, idempotency | On-demand tables |
| S3 Vectors | Mandatory (baseline) | "Stores and retrieves real embeddings" | 1 vector bucket, 1-2 indexes |
| Bedrock | Mandatory (unless instructor approves another endpoint) | Embeddings, synthesis, LLM abstention | Titan Text Embeddings V2 plus one small Claude model, with hard token caps |
| ECS Fargate + ECR + ALB | Mandatory | "At least three independently deployable runtime services" | 3 services, 0.25 vCPU / 0.5 GB each, 1 task (scale to 4 for the experiment) |
| SQS (+ DLQ) | Mandatory in practice | Async jobs, failure/retry experiment, embedding backlog | Standard queues |
| Step Functions | Mandatory in practice | Workflow orchestration, retry policy | 1 standard state machine |
| CloudWatch | Mandatory | Logs, dashboards, alarms, scaling evidence | 7-day log retention, 1 dashboard |
| IAM, VPC, security groups | Mandatory | Least privilege, Neptune in a VPC | 2 AZs; **see the deviation on NAT below** |
| KMS customer-managed keys | Optional | "KMS keys **or approved AWS-managed encryption**" | Use AWS-managed keys ($0) |
| Secrets Manager | Only if a secret exists | Bedrock and AWS use IAM roles, so no secret is needed | Not created |
| NAT gateway | Optional ("NAT or controlled egress") | — | **Not created** (budget deviation below) |
| OpenSearch | Optional | "Only when used by an evaluated tier" | **Not created** |

## 2. Service-by-service estimate for a bounded demo window

Assumption: **two short-lived windows**, then full cleanup.
- Window A (~3 h): pipeline on EMR, Neptune/DynamoDB/S3 Vectors load, smoke test.
- Window B (~5 h): runtime services, experiments, demo recording.
- Neptune and the services run only inside these windows. EMR runs only while jobs and the scaling experiment run (~2.5 h total).

| Service | Unit price | Usage | Estimate |
|---|---|---|---|
| Neptune db.t4g.medium | **E** ~$0.10/h; **V** storage $0.10/GB-month, I/O $0.20/M requests, T4g CPU credits $0.15/vCPU-h | ~8 h, <1 GB, <5 M I/O | **$0 if the Neptune free trial applies** (the pricing page lists free-tier hours for t3/t4g.medium; eligibility is UNVERIFIED for this account), otherwise **~$1-2** |
| EMR (m5.xlarge EC2 + EMR fee) | **E** ~$0.24/node-h | 2 nodes x 2.5 h + scale-out to 4 nodes for ~0.5 h | **~$2.50-3.50** |
| EMR EBS root volumes | **E** ~$0.08/GB-month | 2-4 x 32 GB for hours | <$0.10 |
| ECS Fargate | **E** ~$0.0124 per task-h (0.25 vCPU / 0.5 GB) | 3 tasks x 8 h + ~4 extra tasks x 1 h | ~$0.40 |
| ALB | **E** ~$0.0225/h + LCU | 8 h | ~$0.30 |
| Public IPv4 addresses | **E** $0.005/h per IP | ~6 IPs x 8 h (tasks, ALB, EMR) | ~$0.25 |
| DynamoDB on-demand | **E** cents per million requests | <100 k requests | <$0.10 |
| S3 (standard) | **E** $0.023/GB-month | <5 GB for days | <$0.10 |
| S3 Vectors | **V** storage $0.06/GB-month, PUT $0.20/GB (128 KB minimum per PUT), queries $2.5/M | <1 GB, <10 k queries | <$0.10 |
| Bedrock Titan Embeddings V2 | **E** ~$0.00002 per 1k tokens (unverified on the pricing page) | ~5 M tokens | ~$0.10-0.20 |
| Bedrock Claude (small model) | **E** unknown; the pricing page figures were NOT FOUND | capped at ~1-2 M tokens total | **cap $3** by token limits |
| SQS, Step Functions | free tier or cents | small | <$0.10 |
| CloudWatch | **E** logs $0.50/GB ingested; a dashboard is ~$3/month prorated | <1 GB, 1 dashboard for days | ~$0.50-1 |
| ECR | **E** $0.10/GB-month | <2 GB | <$0.10 |
| Data transfer out | **E** | small | <$0.20 |
| **Expected total** | | | **~$8-13**, about $11-14 without the Neptune free trial |
| **Reserve** | | | ~$11 kept unspent for one rerun and mistakes |

Biggest overrun risks:
1. A resource left running. Neptune is ~$2.40/day, EMR ~$11.50/day for 2 nodes, a NAT gateway ~$1.10/day.
2. An LLM loop without token caps.
3. The query-load experiment at high concurrency calling Bedrock.

Every one of these gets a hard guard (section 5).

## 3. Neptune at low cost (question 5)

- **Recommended:** provisioned `db.t4g.medium`, single writer, created by Terraform at the start of window A and destroyed after window B. It supports the Gremlin and openCypher query languages and the bulk loader from S3, which is all the rubric needs ("Neptune stores and answers graph queries"). Possibly free under the Neptune free trial (pricing page; eligibility UNVERIFIED).
- **Neptune Serverless:** starting capacity 1 NCU (V). The per-NCU-hour price was NOT FOUND on the page. It is not recommended, because idle cost is likely no lower than t4g.medium.
- **Snapshot instead of a long-lived cluster:** take a final snapshot only if the demo must be repeated later. Snapshot storage is cheap, but a restore takes time.
- **No substitute database is proposed.** Local development uses Apache TinkerPop TinkerGraph (in-JVM) for Gremlin contract tests only. That is a test double, not a substitute deployment. The graded demo uses real Neptune.

## 4. Local-first development (no AWS cost)

| Component | Local verification | Real AWS needed for grading |
|---|---|---|
| Hadoop jobs | LocalJobRunner on the DBLP bounded sample | one EMR run |
| Spark analytics | local[*] on Hadoop outputs | one EMR run, plus the scaling event |
| Entity resolution | local, with a gold set | Bedrock adjudication calls (capped) |
| Neptune adapter | TinkerGraph contract tests (same Gremlin traversals) | bulk load plus queries |
| DynamoDB adapter | DynamoDB Local (Java jar, no Docker) | real tables |
| S3 / S3 Vectors adapters | file-system and in-memory adapters behind storage ports | real bucket and index |
| RAG runtime | deterministic fake LLM port for unit tests; real Bedrock only in evaluation | real calls |
| Services | sbt-run HTTP servers locally; images with sbt-jib (no Docker needed) | ECS Fargate |
| Terraform | `terraform fmt`, `validate`, `plan` (plan needs read-only credentials and is free) | the human runs apply |

Most code, and at least 25 tests, can be finished and verified locally before any money is spent.

## 5. Spending guards (required before any approval to apply)

1. **AWS Budgets:** monthly budget $25, with alerts at $5, $10, $15 and $20 (actual) and $20 (forecast). The human creates it in the console, or Terraform does (the first 2 budgets are free).
2. Terraform defaults: EMR `auto_termination_policy` idle timeout of 30 min, managed scaling maximum of 4 nodes, no Spot.
3. No NAT gateway. Fargate tasks get public IPs in public subnets with tight security groups. Neptune sits in private subnets. EMR uses the free S3 gateway endpoint.
4. Bedrock: a per-run token budget in configuration, with the run aborting when it is exceeded. Load-test concurrency levels (1/10/50/100) hit a cached or fake LLM path, except in a small capped real-LLM sample, which is stated in the report.
5. CloudWatch log retention is 7 days.
6. `scripts/cleanup.sh` lists then destroys everything (human-invoked). This inventory is updated after every window, and the AWS cost report is checked the next day.

## 6. Deviations needing human (and possibly instructor) approval

| Deviation | Reason | Grading risk | Alternative |
|---|---|---|---|
| No NAT gateway; Fargate in public subnets with public IPs | ~$1.10/day plus data | Possible deduction under Terraform/security ("private application subnets") | NAT only for window B (~$0.40). **Recommended: allow NAT for the windows only** |
| AWS-managed KMS keys, not customer-managed | $1/key-month | Low; the README allows "approved AWS-managed encryption" | — |
| A1: our own Spark 3.5.8 (Scala 2.13) distribution on EMR YARN | EMR's Spark is Scala 2.12 | If it fails on EMR, the Spark "distributed execution" points are at risk | Fallback A2 (Scala 2.12 module), a human decision |
| Short-lived environment ("deployed application link" will be dead after cleanup) | Budget | Low; the README asks for the link only "when the deployment is still available" | Video plus archived evidence |

## 7. Billable actions that need explicit approval, one by one

1. `terraform plan` with real credentials: **$0**, but needs a read-only IAM profile. Approval needed for credential use.
2. Bedrock model access request in the console: $0.
3. Window A `terraform apply`, which **the human runs**: cost per section 2 (~$4-6).
4. Each EMR job and experiment: costed per run.
5. Window B: services, experiments, demo (~$3-6).
6. Cleanup: frees spend. The human runs it.

## 8. Resource inventory (running)

| Resource | Created | Owner | Est. cost/h | Cleanup command | Deleted (verified) |
|---|---|---|---|---|---|
| none | — | — | — | — | — |

Sources (V):
- https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-vectors-regions-quotas.html (us-east-1 listed)
- https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-vectors-limitations.html (4,096 dimensions, 500 vectors per PutVectors call, 50 metadata keys)
- https://aws.amazon.com/s3/pricing/ (S3 Vectors example rates)
- https://aws.amazon.com/neptune/pricing/ (storage, I/O, CPU credits, 1 NCU starting capacity, free-tier mention)
- https://docs.aws.amazon.com/bedrock/latest/userguide/models-region-compatibility.html (Titan Text Embeddings V2 in-region in us-east-1)

All accessed 2026-11-24.

Not verified:
- Terraform AWS provider resources for S3 Vectors (names and minimum version NOT FOUND in the part of the changelog read). This must be checked in Phase 12. If they are absent, an AWS CLI step inside a scripted Terraform `terraform_data` resource is a fallback, which needs review.
- The Claude model's in-region availability (the summary suggests Geo or Global inference profiles only in us-east-1).
