# Service limits and Region availability

Region: **us-east-1** (human decision, [aws-cost-plan.md](agent-runs/aws-cost-plan.md)). Every row names its source and read date. **VERIFIED** means it was read from an official AWS page or from a read-only account query, as recorded in the cited evidence. **UNVERIFIED** means it is not confirmed.

## Account quotas (read-only queries, orchestrator, 2026-11-29)

Source: [preparation.md](agent-runs/phase-14/preparation.md), "Read-only verification" and the Bedrock quota row.

| Quota | Value | Used by | Status |
|---|---|---|---|
| EC2 Standard On-Demand vCPUs `L-1216C47A` | 16 | EMR peak: four m5.xlarge = 16 vCPU | VERIFIED; no headroom above 4 nodes |
| Fargate On-Demand vCPU `L-3032A538` | 30 | 3 services plus the loader (0.5 vCPU each) | VERIFIED |
| Bedrock Titan Text Embeddings V2, requests/min `L-26C560CE` and tokens/min `L-DE641971` | **applied 0** (AWS default 6,000 requests/min and 300,000 tokens/min, listed as not adjustable) | loader vector step | VERIFIED. **Hard blocker**: every InvokeModel would be throttled |
| Bedrock Nova Micro, tokens/min `L-CFA4FA0D` and requests/min `L-E118F160` | **applied 0** | runtime answer synthesis | VERIFIED. **Hard blocker** for evidence-backed answers |
| Bedrock model access `amazon.titan-embed-text-v2:0`, `amazon.nova-micro-v1:0` | ACTIVE; AUTHORIZED; entitlement, agreement and Region AVAILABLE | both | VERIFIED (access is separate from quota) |

Resolving the Bedrock quotas is `PENDING (human)`, usually through an AWS Support case. Nothing waits on it. The course configuration uses the external-model proxy instead (next section after S3 Vectors), and Bedrock stays the default configurable provider.

## S3 Vectors

Source: storage-engineer report, read 2026-11-29 ([preparation.md](agent-runs/phase-14/preparation.md); [limitations](https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-vectors-limitations.html), [PutVectors](https://docs.aws.amazon.com/AmazonS3/latest/API/API_S3VectorBuckets_PutVectors.html)).

| Limit | AWS value | Implementation |
|---|---|---|
| Vectors per index | 2 billion | at most 15,000 per run (absolute cap); course cap 12,000 |
| Vectors per PutVectors call | 500 | at most 100; the loader batches 20 |
| PutVectors payload | 20 MiB | far below |
| Filterable metadata | 2 KB | application cap 2 KiB |
| Put/delete requests per index | 1,000/s | sequential loader |
| Dimensions | – | application accepts 1-4,096 ([modules/storage/README.md](../modules/storage/README.md)) |
| Region availability in us-east-1 | – | **UNVERIFIED**. The [Regions page](https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-vectors-regions-quotas.html) (read 2026-11-29) lists 34 Regions, but the documentation tool truncated the table and the us-east-1 row was not seen. The Phase 12 provider schema contains `aws_s3vectors_*` resources ([phase-12 verification.md](agent-runs/phase-12/verification.md)), which proves provider support, not Region support |

## External model providers and the Lambda proxy (course configuration)

Bedrock remains the default provider. These limits apply only when `EMBEDDING_PROVIDER=voyage-lambda` and `SYNTHESIS_PROVIDER=anthropic-lambda` are selected ([architecture.md](architecture.md) section 3.1). Voyage and Anthropic pages were not re-read by documentation-engineer. Their sources are as cited in the evidence.

| Item | Value | Source | Status |
|---|---|---|---|
| Voyage `voyage-4-lite` price | $0.02 per 1M tokens; the first 200M tokens are free (voyage-4 family) | docs.voyageai.com pricing, fetched 2026-11-29 ([fallback-integration-plan.md](agent-runs/phase-14/fallback-integration-plan.md) §2) | from the cited fetch |
| Voyage free trial (no payment method) | 10,000 TPM / 3 RPM | human-reported ([model-proxy-contract.md](agent-runs/phase-14/model-proxy-contract.md), amendment v1.1) | human-reported; not on the fetched page |
| Voyage Tier 1 | 16M TPM / 2000 RPM; "Tier 1 requires you add a payment method" | docs.voyageai.com rate-limits, fetched 2026-11-29 (fallback-integration-plan.md §2) | from the cited fetch. **Confirmed active for `voyage-4-lite` by the human** from the Voyage dashboard (model-proxy-contract.md v1.1 update). The vector-load hold is lifted; the load still needs deployment authorization |
| Voyage cost bound per load | Realistic about 3M tokens, $0. Theoretical worst case about 288M tokens, about $1.8 beyond the free tier. The 200M free allowance is not a hard cap | model-proxy-contract.md, "Verification of the Voyage request limits" | estimate |
| `voyage-4-lite` at 256 output dimensions | supported: "1024 (default), 256, 512, 2048" | https://docs.voyageai.com/docs/embeddings (page dated 2026-08-10), per model-proxy-contract.md "Verification of the Voyage request limits" | **VERIFIED** |
| Anthropic `claude-haiku-5-5` price | $0.10 input / $0.50 output per MTok | fallback-integration-plan.md §2 (model table cached 2026-11-03) | from the cited source |
| Anthropic funding | $5 prepaid, auto-reload off, no further purchases | model-proxy-contract.md v1.1 | human decision |
| Proxy request bounds | embed: 1-64 texts, ≤ 16,384 UTF-8 bytes each, ≤ 512 KiB in total. Synthesize: `system` + `factsJson` ≤ 32 KiB, `maxTokens` 1-4096, response text ≤ 40 KiB | model-proxy-contract.md, "Wire format" | contract |
| Lambda invocation payload | 6 MB each for request and response (synchronous) | [Lambda quotas](https://docs.aws.amazon.com/lambda/latest/dg/gettingstarted-limits.html), read 2026-11-29 by documentation-engineer; also [fallback-infra-report.md](agent-runs/phase-14/fallback-infra-report.md) | VERIFIED (AWS docs). The contract bounds stay far below it |
| Lambda zip size | 50 MB | fallback-infra-report.md, "Feasibility" | from infra-engineer's AWS docs lookup |
| Lambda function settings | python3.12, arm64, 256 MB, 60 s timeout, no reserved concurrency (`model_proxy_reserved_concurrency = -1`, contract v1.2) | model-proxy-contract.md, `infra/terraform/environments/course.tfvars` | configuration |
| **Unreserved concurrency (v1.2 deviation)** | The account's `UnreservedConcurrentExecutions` is 10 (human read-only check), so reservations of 2 cannot be applied. `-1` means no reservation, not throttling (0): verified offline by infra-engineer. Aggregate bounds: peak about 9 of 10 concurrent, at most 12 vendor requests per question. Query-load experiments ≤ 6 concurrent and never during a load. Hard caps: Anthropic $5 prepaid (auto-reload off) and the Voyage cost bound above | model-proxy-contract.md amendment v1.2 | human-reported quota; offline verification. Live behaviour **PENDING** |
| Lambda interface endpoint | supports Invoke with private DNS | fallback-infra-report.md, "Feasibility" | from infra-engineer's AWS docs lookup. The PrivateLink price is UNVERIFIED |

## Compute sizing

| Item | Value | Source |
|---|---|---|
| Loader Fargate task | 0.5 vCPU / 2048 MiB, heap 1536 MiB; a valid Fargate pair | [task-size table](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/fargate-tasks-services.html) via infra-engineer; measured peak 1,177 MiB ([preparation.md](agent-runs/phase-14/preparation.md)) |
| Runtime tasks | 3 × 0.5 vCPU / 1 GiB | [preparation.md](agent-runs/phase-14/preparation.md), cost table |
| EMR primary m5.xlarge (16 GiB) | documented daemon heaps 9,091 MiB, plus ER `-Xmx6g`: worst case 14,755 MiB | [EMR daemon settings](https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-hadoop-daemons.html) via infra-engineer. Fits, but tightly; x86_64 not tested |
| EMR release | emr-7.14.0 (Spark 3.5.8, Hadoop 3.4.2-amzn-2) | `project/Versions.scala` |
| Neptune | db.t4g.medium, single writer | [aws-cost-plan.md](agent-runs/aws-cost-plan.md) |

## Application bounds (code constants)

| Bound | Value | Source |
|---|---|---|
| Hadoop input | 10 MB per file, 10,000 records across all inputs, 262,144 B per record | `datasets/dataset-manifest.yaml` (`enriched-2026-11-29` limits) |
| Graph load | 128 MiB and 250,000 records per dataset; CSV 256 MiB | [preparation.md](agent-runs/phase-14/preparation.md), storage-engineer row |
| Semantic corpus | 15,000 documents, 128 MiB and 250,000 rows per dataset, 8 KiB model input | rag-engineer row; [modules/rag/README.md](../modules/rag/README.md) |
| DynamoDB payload | 380 KiB application cap (AWS item limit 400 KB) | [modules/storage/README.md](../modules/storage/README.md), [DynamoDB constraints](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/Constraints.html) |
| Neptune reads | 100 direct results, 5-hop paths, 750 ms client, 450 ms query hint | [modules/storage/README.md](../modules/storage/README.md) |
| Loader deadline | course 90 min (`loader_deadline_ms = 5400000`) | `infra/terraform/environments/course.tfvars` |

## Not verified

- Neptune and EMR prices are estimates (E) in [aws-cost-plan.md](agent-runs/aws-cost-plan.md).
- Whether the account receives free-tier or credit coverage for each service is UNVERIFIED.
- `head-object --checksum-mode` support on the EMR 7.14 CLI is UNVERIFIED (fails closed).
