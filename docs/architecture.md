# ScholarChain architecture

Status: Phase 17 draft (2026-11-29). The diagrams show the implemented repository at commit `d1ec696` (Phase 14 preparation, [commit.txt](agent-runs/phase-14/commit.txt)). **Nothing has been deployed to AWS yet** ([preparation.md](agent-runs/phase-14/preparation.md), line 3). AWS components are drawn from Terraform (`infra/terraform/*.tf`) and from the adapter code. They are not observed running.

## 1. Build-time view: sbt module graph

The dependency direction is accepted architecture (decision 2, `CLAUDE.md`) and is enforced by the `checkModuleGraph` task in `build.sbt` (Phase 2, [phase-02 review](agent-runs/phase-02/review-report.md)).

```mermaid
graph LR
  core["core<br/>domain records, IDs,<br/>JSON contracts, config"]
  hadoop["hadoop<br/>MapReduce ingestion"] --> core
  er["entityResolution<br/>blocking, features, policy"] --> core
  spark["sparkAnalytics<br/>temporal coauthor graph"] --> core
  storage["storage<br/>S3, Neptune, DynamoDB,<br/>S3 Vectors adapters"] --> core
  rag["rag<br/>planner, retrieval,<br/>synthesis, verifier"] --> core
  rag --> storage
  services["services<br/>REST roles + loader"] --> core
  services --> storage
  services --> rag
  tests["tests/**<br/>cross-module, adversarial"] -.-> services
```

Rules: no module depends on `hadoop` or `sparkAnalytics`; batch modules exchange data only through persisted datasets whose schemas live in `core`; `rag` reaches stores only through `storage` ports.

Packaging (Phase 13, [agent-report.md](agent-runs/phase-13/agent-report.md) part A): `sbt packageAll` builds the Hadoop, ER and Spark job jars, the services assembly and one linux/amd64 image based on the pinned `eclipse-temurin:17.0.21.1_2-jre-jammy` digest. It also writes `target/package-manifest.json`. On the build machine, two clean rebuilds produced byte-identical jars. Image reproducibility is not claimed.

## 2. Batch path

```mermaid
flowchart LR
  subgraph Sources["datasets/samples/sets/enriched-2026-11-29"]
    D[DBLP XML<br/>1,402 records]
    C[Crossref works<br/>1,402]
    OW[OpenAlex works<br/>1,402]
    OA[OpenAlex authors<br/>600]
    O[ORCID iDs<br/>300]
  end
  Sources --> H["Hadoop MapReduce<br/>normalize, pairs, blocking<br/>(EMR 7.14.0 / LocalJobRunner)"]
  H -->|"works, mentions, teams,<br/>coauthor pairs, match candidates<br/>+ run manifest"| ER["Entity resolution<br/>er-policy-v1, offline abstaining adjudicator<br/>(single JVM, -Xmx6g)"]
  ER -->|"match-decisions, canonical-researchers,<br/>authorships + manifest"| SP["Spark analytics<br/>degree, team size, components,<br/>coreness, communities, bridge, paths, windows"]
  SP -->|"graph-nodes, graph-edges, metrics,<br/>communities, paths + manifest"| EFS[(EFS snapshot<br/>read-only to loader)]
  SP --> S3[(S3 lake<br/>zone/v1/runId/...)]
  EFS --> L["Loader task (ECS Fargate,<br/>services 'load' role)"]
  L -->|openCypher CSV bulk load| N[(Neptune)]
  L -->|"embeddings (Titan V2 default;<br/>Voyage via proxy in course, 3.1),<br/>PutVectors (5 indexes)"| V[(S3 Vectors)]
  L -->|RunLedger, ArtifactRegistry| DDB[(DynamoDB)]
  L -->|staged CSV, text, checkpoints| S3
```

- On AWS, a Step Functions state machine (`workflow.tf`) starts an EMR cluster (`emr.tf`, managed scaling 2 to 4 nodes). `infra/terraform/emr-pipeline.sh` runs the Hadoop, ER and Spark steps with all five staged inputs ([preparation.md](agent-runs/phase-14/preparation.md), infra-engineer rows).
- Locally, `scripts/run-bounded-pipeline.sh --env local` runs the same three stages with Hadoop's LocalJobRunner and Spark `local[*]`.
- Why Hadoop first: MapReduce performs the large, embarrassingly parallel parse, normalize and pair-generation work as required by the course. Spark consumes those outputs and never reparses raw data (`CLAUDE.md` boundary rules).
- Why the loader is a one-off ECS task: Neptune is private and there is no NAT gateway, so loading must run inside the VPC. The loader reuses the jobs image (human decision, [preparation.md](agent-runs/phase-14/preparation.md), "Human decisions").

## 3. Runtime path

```mermaid
flowchart TB
  Client -->|HTTPS| APIGW[API Gateway HTTP API<br/>+ VPC link]
  APIGW --> ALB[Internal ALB]
  ALB --> Q["query role :8080<br/>POST /v1/query"]
  ALB --> J["jobs role :8081<br/>GET /v1/jobs/..."]
  ALB --> R["read role :8082<br/>evidence, explain, graph"]
  Q --> WF
  J --> WF
  subgraph WF["CollaborationWorkflow (modules/rag)"]
    P[Query planner v1] --> RR[Researcher resolver]
    RR --> M[Graph metrics]
    RR --> PF[Path finder]
    RR --> CA[Community analyst]
    RR --> SC[Semantic context]
    M --> EB[Evidence builder]
    PF --> EB
    CA --> EB
    SC --> EB
    EB --> AS["Answer synthesis<br/>default: Bedrock Converse, Nova Micro<br/>course: Anthropic via proxy (3.1)"]
    AS --> CV[Claim verifier]
  end
  M & PF & CA --> NR[(Neptune<br/>read-only role)]
  SC --> VR[(S3 Vectors + S3 text)]
  CV --> AUD[(DynamoDB<br/>QuerySession, EvidenceBundle,<br/>service state)]
  R --> NR
  R --> AUD
```

- The three roles start from one artifact with `java -jar <services-assembly.jar> query|jobs|read` ([modules/services/README.md](../modules/services/README.md)). On AWS they are three ECS Fargate services (`runtime.tf`, `service_desired_counts`).
- Deterministic graph and metric reads are authoritative for counts, hops, components, communities and bridge values. The model only selects and copies certified claims with evidence IDs. Unsupported, partial or contradictory output is withheld ([modules/rag/README.md](../modules/rag/README.md), "Phase 9").
- Asynchronous queries are durable job records in DynamoDB. The jobs role leases them by compare-and-set.

### 3.1 External model proxy (course configuration; not deployed)

Sources: [model-proxy-contract.md](agent-runs/phase-14/model-proxy-contract.md) (v1 and amendment v1.1), [fallback-infra-report.md](agent-runs/phase-14/fallback-infra-report.md), `infra/terraform/model-proxy.tf`.

**Why it exists.** The Bedrock applied quotas are 0 ([service-limits.md](service-limits.md)). The basis for using Voyage and Anthropic is in [final-report.md](../reports/final-report.md) section 12.1.

**Bedrock remains the default.** `EMBEDDING_PROVIDER` and `SYNTHESIS_PROVIDER` default to `bedrock`. Only the course tfvars select `voyage-lambda` and `anthropic-lambda`.

```mermaid
flowchart LR
  subgraph VPC["VPC (private subnets, no NAT, no internet gateway)"]
    LD["loader task role<br/>-ecs-loader"]
    QR["query task role<br/>-ecs-query"]
    JB["jobs task role<br/>-ecs-jobs"]
    EP["Lambda interface endpoint<br/>(PrivateLink, private DNS, 443)"]
    LD -->|"invoke embed only"| EP
    QR -->|"invoke embed + synthesize"| EP
    JB -->|"invoke embed + synthesize"| EP
  end
  EP --> FE["Lambda scholarchain-course-model-embed<br/>(not in a VPC)"]
  EP --> FS["Lambda scholarchain-course-model-synthesize<br/>(not in a VPC)"]
  FE -->|"own secret only"| SM1[("Secrets Manager<br/>model/voyage-api-key")]
  FS -->|"own secret only"| SM2[("Secrets Manager<br/>model/anthropic-api-key")]
  FE -->|"HTTPS POST /v1/embeddings"| VO["api.voyageai.com<br/>voyage-4-lite, 256 dims"]
  FS -->|"HTTPS, anthropic SDK messages.create"| AN["api.anthropic.com<br/>claude-haiku-5-5"]
```

- **Exact-ARN invoke.** IAM allows `lambda:InvokeFunction` only on the two exact, unqualified function ARNs. The loader can call embed only. The query and jobs roles can call both, and the jobs grant was added in contract v1.1. The read role and the execution roles get no Lambda action.
- **Endpoint policy.** The endpoint allows invoke only on the two functions, and only for the query, jobs and loader roles (`aws:PrincipalArn`). Live behaviour of that condition is UNVERIFIED.
- **No other path out.** There is no function URL, no API Gateway for the proxy and no public ECS IP. Each function reaches only its fixed vendor host, and the host is fixed in code, not by a firewall.
- **Wire format.** Versioned JSON over a synchronous Lambda payload. Expected failures return an `error` object with a retryable flag. Retries are bounded: at most 2 in the proxy, at most 1 in the Scala caller for embeddings, and none for synthesis.
- **Spend bound.** No reserved concurrency (`-1`), because the account's unreserved concurrency is 10, so spend is bounded at application level and by the hard caps (contract v1.2). The loader vector cap is 12,000, and Anthropic calls are bounded per experiment manifest.
- **Status.** Terraform passes its offline tests (16/0), and the Scala adapter is `modules/rag/.../ModelProxy.scala`. The function code (Codex) is imported into `lambdas/model-proxy/`. The fallback re-review returned APPROVE ([fallback-review-report.md](agent-runs/phase-14/fallback-review-report.md)). The independent ScholarChain review of the Lambda code and the packaging verification are **PENDING**. Every live result is **PENDING**.

## 4. Infrastructure summary (Terraform, not applied)

The ratified enabled-workload plan (2026-11-27) had 214 adds, 0 changes, 0 destroys and saved-plan SHA-256 `34a621d3…6efb` at commit `c76813d` ([phase-12 human-gate.md](agent-runs/phase-12/human-gate.md)). It **cannot be used for deployment as is**, because `deploy.sh` requires the plan's `artifact_revision` to equal the checked-out commit ([preparation.md](agent-runs/phase-14/preparation.md), blocker 3). A new plan is PENDING (human).

| Area | Terraform files | Notes |
|---|---|---|
| Network | `network.tf`, `ingress.tf` | One VPC; private subnets; interface endpoints; no NAT; internal ALB behind API Gateway VPC link |
| Data | `data.tf`, `encryption.tf` | S3 lake (versioned, public access blocked), DynamoDB tables, Neptune cluster, S3 Vectors bucket and indexes, EFS, 2 KMS keys |
| Compute | `emr.tf`, `runtime.tf`, `loader.tf`, `workflow.tf` | EMR 7.14.0 with managed scaling; ECS cluster with three services; loader task; Step Functions; SQS with a dead-letter queue |
| Identity | `identity.tf`, `loader.tf` | 11 IAM roles with inline, scoped policies (for example the loader's seven statements). Phase 14 fallback (not in the ratified plan): a dedicated loader execution role `-ecs-loader-execution` with no Secrets Manager access (repair A1) |
| Model proxy | `model-proxy.tf` | Behind `enable_external_model_proxy` (default false, true in course): 2 non-VPC Lambda functions with one role each, 2 secrets created empty, a Lambda interface endpoint (section 3.1) |
| Observability | `observability.tf` | Log groups (7-day retention), metric filters, alarms, dashboard, CloudTrail vector data events, budget |
| Toggles | `environments/course.tfvars` | `enable_neptune`, `enable_runtime` and `enable_emr` default to `false`; services at 0 tasks |

## 5. Not implemented

- OpenSearch (optional tier): not implemented.
- Distributed entity resolution: ER runs on one JVM ([modules/entity-resolution/README.md](../modules/entity-resolution/README.md), "Limits").
- A live LLM adjudicator for ER: the adjudicator always abstains (`offline-abstain/v1`).
- CI workflow (`.github/**`): none.
