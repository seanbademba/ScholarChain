# ScholarChain final report

Author: **Abdoulaye Diallo**, **[adial9@uic.edu](mailto:adial9@uic.edu)**

[Narrated ScholarChain demonstration](https://youtu.be/2e7Pq-SSEr0)

**Evidence cutoff: November 30, 2026, after activation and two limited live semantic smokes.** The application and published images are pinned to REV5, `314d06450d6901efe6e79e4a7a51b5b9da0d1236`. Distributed Hadoop, entity resolution and Spark artifacts were verified on AWS. A live Voyage run wrote **11,832 vectors** to S3 Vectors. R2 deployed API Gateway with ten routes. The subsequent activation record verified three ECS services at one task each. Two live semantic smokes reached real retrieval and Anthropic synthesis, then abstained with zero verified claims. Neptune graph ingestion remains unresolved. [Sanitized live evidence](../docs/agent-runs/phase-14/evidence/final-live/) · [Results and limits](#26-verified-live-results-and-recovery)

## 1. Problem and motivation

ScholarChain answers which researchers have the broadest and most diverse sets of coauthors, how researchers are connected through coauthorship, and which researchers bridge collaboration communities. It answers with explanations whose every numerical, path and identity claim cites retrievable evidence. Publication counts alone do not distinguish collaboration breadth from repetition, so the system computes graph metrics over a resolved coauthorship graph.

## 2. Research questions and metrics

The three README questions map to these metrics:
- **Q1, breadth and team size:** distinct coauthor count, weighted degree, publication count, mean and maximum team size, and the works with the largest teams.
- **Q2, connectivity:** direct collaborators, bounded shortest paths of up to 5 hops, connected components and their sizes.
- **Q3, bridges:** communities from weighted label propagation, a participation-coefficient bridge score and coreness.

All metrics are implemented in `modules/spark` ([phase-06 agent-report.md](../docs/agent-runs/phase-06/agent-report.md)). The bridge measure is the participation coefficient, not betweenness.

## 3. Datasets and licences

The datasets are DBLP (CC0 1.0, ODC-BY secondary), OpenAlex (CC0), Crossref (a prose "use for any purpose" statement with no SPDX ID) and ORCID (Public API terms; only iDs are committed, and the anonymous-read fit is UNVERIFIED). The bounded set `enriched-2026-11-29` has 1,402 DBLP records with matching Crossref and OpenAlex works, 600 OpenAlex authors and 300 ORCID iDs. That is 5,106 input records, with a SHA-256 for every file (`datasets/dataset-manifest.yaml`). Known limitation: 57% of the records are SIGIR papers, and there are no journal articles.

## 4. Agentic software factory architecture

A main Claude Code session is the orchestrator. It routes work orders to 18 subagents with disjoint ownership, and the subagents never invoke one another. The constitution is `CLAUDE.md`, [docs/agents.md](../docs/agents.md), `.claude/settings.json`, 5 hooks, 5 commands and `.mcp.json`. The validator passes with 0 failures (replayed 2026-11-29).

## 5. Authority and ownership design

Every path has one writer, enforced by `enforce-ownership.sh`. code-reviewer has no write tools. Only the human runs `terraform apply` and `cleanup.sh`. Release and deployment records are create-only. The main session writes only `docs/agent-runs/**`. See [docs/agents.md](../docs/agents.md) sections 2 and 5.

## 6. Human gates and repair loops

Each phase ended with a human gate and a recorded commit hash (`docs/agent-runs/phase-NN/commit.txt`). Repair records exist for Phases 4, 7, 8, 9, 10 and 11 (`repair-NN.md`). Phase 1 took 10 hardening rounds before ratification. Evidence gaps are listed in [deliverables-index.md](../docs/deliverables-index.md) (D03).

**Provenance of the work:**
- Code: agent-generated. No manual source edits are recorded in the gates read for this draft (for example Phases 4 and 6). A full per-phase audit is PENDING (human).
- Prompts, decisions and ratifications: human-authored.
- Gold labels: not yet produced.

## 7. Hadoop pipeline

Three MapReduce jobs:
1. **normalize:** StAX DBLP parsing with no XXE, plus Crossref, OpenAlex works and OpenAlex authors, with deterministic deduplication.
2. **pairs:** n(n-1)/2 coauthor pairs, with oversized teams rejected and counted.
3. **blocking:** exact DOI, exact ORCID and name blocks.

On the earlier sample: 702 works and 11,488 pairs. An independent recount of the DBLP pairs gave 5,694, equal to the job output ([phase-04 agent-report.md](../docs/agent-runs/phase-04/agent-report.md)). Phase 11 found that the input-record cap was not enforced; this was repaired and regression-tested. On the enriched course snapshot, all distributed Hadoop stages completed in EMR attempt 04. Attempt 05 verified and reused that Hadoop output. The manifest SHA-256 and run identity are in section 26. [Archived EMR attempts](../docs/agent-runs/phase-14/evidence/README.md)

## 8. Entity resolution

Policy `er-policy-v1` combines hard rules, weighted features and thresholds (accept 0.92, reject 0.35). The LLM adjudicator is offline and always abstains. Silver evaluation, ORCID hidden: 1.0% false positives on 1,062 negatives (28.1% on same-name homonyms), precision 0.997, recall 0.127 and abstention 0.779. Leakage and base-rate caveats are disclosed ([evaluation.md](../docs/evaluation.md) section 3). ER ran on the EMR primary in one JVM and completed 591,954 decisions for the enriched snapshot. Attempt 05 reused the committed ER artifact with validated lineage. Human-labelled gold evaluation remains pending. [Archived EMR evidence](../docs/agent-runs/phase-14/evidence/README.md)

## 9. Spark graph analytics

Spark builds a per-window CoauthorEdge graph from RDD joins and `reduceByKey`, and computes:
- distinct and weighted degree and team statistics;
- min-label components;
- coreness by peeling;
- label-propagation communities;
- the participation-coefficient bridge score;
- bounded BFS paths and temporal summaries.

Known-graph tests check exact answers. Enriched local run for 2019-2024: 4,013 researchers, 19,709 coauthor edges and 412 communities. Spark completed in YARN in attempt 05 using verified attempt 04 inputs. The local metrics above remain labelled as local observations. See section 26.

## 10. Storage architecture

| Store | Role |
|---|---|
| S3 | immutable `<zone>/v1/<runId>/` lake |
| Neptune | openCypher bulk load, read-only runtime role |
| DynamoDB | RunLedger, ArtifactRegistry, QuerySession, EvidenceBundle, EntityLinkCache, service state |
| S3 Vectors | 5 cosine indexes |

All writes are immutable by key ([modules/storage/README.md](../modules/storage/README.md)). An end-to-end local load with fakes wrote 34,348 vertices, 103,481 edges and 11,832 vectors, and the rerun wrote 0. Live Neptune load 01 failed after staging 34,348 vertices, 103,481 edges and 4,013 metrics. Live vectors-only load 02 succeeded. Section 26 distinguishes staged graph counts from verified persistence.

## 11. S3 Vectors and OpenSearch

Embeddings go to 5 indexes (researcher, community, paper, path, topic-institution), all with 256 dimensions. Titan Text Embeddings V2 is the default provider. The course configuration selects Voyage `voyage-4-lite` at 256 dimensions instead (section 12.1). Keys hash the document type, document ID and model version, so Voyage vectors (`voyage-4-lite-256-v1`) and Titan vectors never share a key. The S3 text checksum is verified on retrieval. The course cap is 12,000 vectors. The live vectors-only loader rendered and staged 11,832 documents and wrote 11,832 vectors with zero skips or failures. A post-load index sample was verified. The recorded write count exceeds the README's 10,000 minimum. See section 26. **OpenSearch is not implemented.**

## 12. Runtime agents

`CollaborationWorkflow` runs: planner, resolver, metrics, paths, communities, semantic context, evidence builder, synthesis and claim verifier. Synthesis uses Bedrock Converse by default, or Anthropic through the model proxy (section 12.1). The model can only copy certified claims with evidence IDs. Ambiguous names cause abstention. Local tests use stub models. The Bedrock applied quota is 0. The live ingestion run exercised Voyage embeddings. Two live smokes verified semantic retrieval and Anthropic synthesis. Both produced abstentions with zero verified claims. Graph-backed evidence verification remains unverified. [Sanitized live evidence](../docs/agent-runs/phase-14/evidence/final-live/)

### 12.1 Model and provider choices, and the fallback architecture

**Basis.** This is the wording of [fallback-integration-plan.md](../docs/agent-runs/phase-14/fallback-integration-plan.md) §1, copied exactly:

> We are following the professor's **classroom instruction**. In class he told students to rely on his answers to classmates who have the same Bedrock problem, instead of sending duplicate emails. He approved two classmates (Jose Olmos and Manan Patel) to use **Voyage AI `voyage-4-lite`** for embeddings and the **direct Anthropic API** for synthesis, because of Bedrock account restrictions. **This project does not claim its own individual approval.** It follows the classroom instruction and the accommodations approved for classmates.

The professor's conditions are listed in the same section, as relayed by the human: Bedrock stays configurable; real ingestion, retrieval and synthesis are shown; every other component stays on AWS; models, configuration, costs and evidence are documented; and cumulative gross spend stays within $25.

**Providers.** Each choice is configuration ([modules/services/README.md](../modules/services/README.md), "Model providers"; [model-proxy-contract.md](../docs/agent-runs/phase-14/model-proxy-contract.md)):

| Purpose | Default (Bedrock) | Course configuration | Setting |
|---|---|---|---|
| Embeddings | Titan Text Embeddings V2, 256 dimensions | Voyage `voyage-4-lite`, 256 dimensions, revision `voyage-4-lite-256-v1`; `inputType=document` for the corpus, `query` at runtime | `EMBEDDING_PROVIDER=bedrock\|voyage-lambda` |
| Synthesis | Bedrock Converse, Nova Micro | Anthropic `claude-haiku-5-5`, `maxTokens` ≤ 4096, effort `low`, no temperature | `SYNTHESIS_PROVIDER=bedrock\|anthropic-lambda` |

**Bedrock remains the default configurable provider.** An unset or blank provider means `bedrock`. The Bedrock IAM grants and endpoints remain. Only `environments/course.tfvars` selects `voyage-lambda` and `anthropic-lambda`.

`voyage-4-lite` at `output_dimension=256` is VERIFIED: https://docs.voyageai.com/docs/embeddings (page dated 2026-08-10), voyage-4-lite row "1024 (default), 256, 512, 2048" ([model-proxy-contract.md](../docs/agent-runs/phase-14/model-proxy-contract.md), "Verification of the Voyage request limits").

**Architecture.** The VPC has no NAT and no internet gateway, so the ECS tasks cannot reach either vendor directly. See [architecture.md](../docs/architecture.md) section 3.1. The path is:
1. The ECS tasks call `lambda:InvokeFunction` synchronously on two exact, unqualified function ARNs, through a Lambda interface VPC endpoint (PrivateLink) with private DNS.
2. The two functions, `scholarchain-course-model-embed` and `scholarchain-course-model-synthesize`, run outside any VPC.
3. Each function reads only its own key from Secrets Manager and calls one fixed host: `api.voyageai.com` or `api.anthropic.com`.

The loader task role may invoke embed only. The query and jobs task roles may invoke both functions (contract amendment v1.1, chosen by the human). No ECS role can read a provider secret.

**Lambda quota deviation (contract v1.2).** The account's `UnreservedConcurrentExecutions` is 10, so the planned reservation of 2 per function cannot be applied. The human authorized `model_proxy_reserved_concurrency = -1` (no reservation; shared pool), which infra-engineer verified offline means no reservation, not throttling (0). Aggregate bounds: peak about 9 of 10 concurrent calls, at most 12 vendor requests per question. The query-load experiment cap is ≤ 6 and never during a load. The hard spend caps are the Anthropic $5 prepaid credit (auto-reload off) and the Voyage cost bound: about $0 realistic, about $1.8 theoretical worst case per load beyond the free tier. The Voyage free allowance is not a hard cap ([model-proxy-contract.md](../docs/agent-runs/phase-14/model-proxy-contract.md) v1.2 and "Verification of the Voyage request limits").

**Implementation status:**
- Terraform: `infra/terraform/model-proxy.tf`, behind `enable_external_model_proxy`. `terraform test` 16 passed, 0 failed ([fallback-infra-report.md](../docs/agent-runs/phase-14/fallback-infra-report.md)). The course plan applied the Lambda proxy and the endpoint. Live Voyage-backed ingestion verified the embedding path. See section 26.
- Scala: `ModelProxy.scala` and the provider selection in `ServiceMain` and `SnapshotLoad`. Tests: 556; the test marker reads `2026-11-30T04:48:04.875603Z tests=556`.
- Review: the combined review returned REQUEST_CHANGES; the **targeted re-review returned APPROVE** (2026-11-29, [fallback-review-report.md](../docs/agent-runs/phase-14/fallback-review-report.md)):
  - Socket timeout: an Apache5 client with a 65 s socket timeout, with a test. The MEDIUM finding is closed.
  - Jobs grant: jobs and query invoke both functions on exact ARNs, matching contract v1.1.
  - LOW: `apache5-client` is now declared explicitly in `build.sbt`.
- **Lambda proxy verification.** Independent integration review approved the submission scope. The recorded Python suite passed 23 tests and two builds produced a byte-identical 19,059,984-byte ZIP with SHA-256 `8b422c27b82ac52c0bbbde786afa3bf5b6d36be5ec95efc45cc2ceb70ddf51e8`. The bundle uses `anthropic==2.14.0` and 16 hash-pinned dependencies. The submission records a human-approved ownership exception for `lambdas/**`. [Integration and review evidence](../docs/agent-runs/phase-14/commit-readiness.md) · [Dependency lock](../lambdas/model-proxy/requirements.lock)
- Live results: recorded vector ingestion passed. Both live semantic smokes retrieved indexed paper evidence and invoked Anthropic. Both abstained. Verified semantic claims and graph-backed smokes remain pending. [Sanitized live evidence](../docs/agent-runs/phase-14/evidence/final-live/)

## 13. Microservices and API

There are three roles, `query`, `jobs` and `read`, each deployable separately from one artifact. The API has versioned routes, typed errors, idempotency keys, async jobs, health and readiness checks, bearer digests and scoped rights ([api-reference.md](../docs/api-reference.md)).

## 14. Terraform architecture

The Terraform has a private VPC with no NAT, interface endpoints, API Gateway to an internal ALB, ECS Fargate, EMR with managed scaling 2-4, Neptune, S3, DynamoDB, S3 Vectors, EFS, Step Functions, SQS with a DLQ, KMS, a budget and CloudTrail vector events. The Phase 14 fallback adds `model-proxy.tf`: two non-VPC Lambda functions, two secrets created empty, and a Lambda interface endpoint. It also adds the loader execution role ([fallback-infra-report.md](../docs/agent-runs/phase-14/fallback-infra-report.md)).

The ratified plan had 214 adds and 0 destroys, SHA-256 `34a621d3…6efb`. trivy reported 0 Critical, 4 High, 1 Medium and 19 Low, each with a disposition ([phase-12 verification.md](../docs/agent-runs/phase-12/verification.md)). The human applied R2 with the two REST import fixes. Section 26 gives the source pin, plan checksum, apply outcome and staging boundary.

## 15. Automation

Source-controlled scripts: `check`, `package`, `plan`, `deploy` (staged, never wraps apply), `smoke-test`, `run-bounded-pipeline`, `run-experiment`, `archive-evidence`, `rollback` and `cleanup` (human-only). `check.sh --env local --scope static`: env-matrix 410/0, Terraform tests 7/7. Two clean rebuilds produced byte-identical jars ([phase-13 agent-report.md](../docs/agent-runs/phase-13/agent-report.md)). See [runbook.md](../docs/runbook.md) and [reproducibility.md](../docs/reproducibility.md).

## 16. Security and threat model

See [threat-model.md](../docs/threat-model.md).

## 17. Elasticity experiments

PENDING (live AWS; experiment-engineer, [experiments/README.md](../experiments/README.md)).

## 18. Retrieval and answer evaluation

Available evidence includes interface-level tests with synthetic data and a verified live ingestion run. Two live smoke queries retrieved paper evidence and invoked Anthropic, then abstained with zero verified claims. Retrieval quality, verified answer quality and graph-backed evidence grading remain open. [Evaluation methods](../docs/evaluation.md)

## 19. Agentic factory evaluation

- 525 tests at `d1ec696` and 556 in the later Phase 14 integration evidence. A full suite at the exact REV5 commit was not verified for this report. [Phase 14 commit readiness](../docs/agent-runs/phase-14/commit-readiness.md)
- Independent code-reviewer verdicts in every phase with a review report.
- Recorded REQUEST_CHANGES loops, for example Phase 1 round 5 and the Phase 14 pipeline repair round 1.
- Recorded process deviations: an unshown probe in Phase 14, and scratch experiments run before the print-before-run rule.
- Guard false positives were recorded and worked around only by alternative tools, never by bypassing a real restriction.

Quantitative factory metrics are PENDING (orchestrator).

## 20. Cost analysis

Estimate: about $3.85-5.10 for the Phase 14 window, about $7-11 with retention, and about $9-15 with Phase 15. All figures are gross, before credits, under a $25 ceiling ([phase-14 preparation.md](../docs/agent-runs/phase-14/preparation.md)). The load 02 operator record reported $0.16 gross AWS spend before the run and a $1.00 authorized run bound. At approximately 4:26 PM CST, AWS Budgets also reported $0.16 gross with credits and refunds excluded. AWS reporting can lag. Final AWS charges and external provider invoices remain unverified. Observed Haiku usage was 3,352 input and 763 output tokens, for an estimated $0.0007167 at the recorded list prices. [Provider usage and pricing](../docs/agent-runs/phase-14/evidence/final-live/provider-usage.json)

External models and the proxy. Every figure is an estimate, and all spend counts inside the $25 gross ceiling:

| Item | Funding or price | Estimate | Source |
|---|---|---|---|
| Anthropic API (`claude-haiku-5-5`, $0.10 / $0.50 per MTok in/out) | **$5 prepaid credit, auto-reload off, no further purchases** | about $0.10 for about 100 calls; at most $5 | [model-proxy-contract.md](../docs/agent-runs/phase-14/model-proxy-contract.md) v1.1; [fallback-integration-plan.md](../docs/agent-runs/phase-14/fallback-integration-plan.md) §2, §6 |
| Voyage `voyage-4-lite` ($0.02 per 1M tokens, 200M free tokens) | payment method added; 16M TPM / 2000 RPM confirmed by the human; the free allowance is not a hard cap | about $0 realistic (about 3M tokens); about $1.8 theoretical worst case per load beyond the free tier | [model-proxy-contract.md](../docs/agent-runs/phase-14/model-proxy-contract.md) v1.1 update and "Verification of the Voyage request limits" |
| Proxy AWS cost (Lambda, interface endpoint, logs, secrets) | AWS | about $0.20-0.35, worst case about $1.1. **UNVERIFIED**: the PrivateLink rates were not confirmed | [fallback-infra-report.md](../docs/agent-runs/phase-14/fallback-infra-report.md), "Cost" |

The NAT gateway in the plan (D5, about $1-2) was not built. The Lambda proxy replaced it. Actual external spend: PENDING.

## 21. Failures and incidents

Recorded in the evidence:
- JDK 23/27 incompatibility with Hadoop and Spark.
- ER out of memory at the default heap, fixed with 6 GiB.
- A SIGPIPE (exit 141) in the dataset fetch.
- An enriched snapshot that exceeded the loader bounds, which were then raised.
- The Bedrock quota of 0. This led to the external-model fallback (section 12.1).
- Review finding A1: the loader used the shared ECS execution role, which can read the runtime secrets, and the operator could pass that role into the task-role slot. This was repaired with a dedicated `-ecs-loader-execution` role that has no Secrets Manager access, and with PassRole limited to the two loader roles. The reviewer recorded A1 as closed ([fallback-review-report.md](../docs/agent-runs/phase-14/fallback-review-report.md), "Passes").

Live records capture four incomplete EMR attempts, a successful Spark resume, a Neptune load failure and the subsequent vectors-only success. R2 corrected two API import failures before staging verification. Activation recovered recurring ECS task-definition replacements by aligning definitions with the provider's registered form. The presenter CIDR recovery restored authorized HTTP access. See section 26. [Archived EMR attempts](../docs/agent-runs/phase-14/evidence/README.md)

## 22. Threats to validity

- Silver labels and tuning leakage.
- A venue-skewed sample.
- Linear yield extrapolation.
- Performance and quality measurements cover a bounded sample. The live vectors-only run is a single observation.
- A single machine for the determinism checks.

## 23. Limitations

- API Gateway and all three ECS roles are deployed and activation is verified. Neptune graph ingestion, successful verified semantic answers and full live acceptance remain pending.
- **Deviation: external models.** The course configuration uses Voyage and Anthropic instead of Bedrock. The basis is the classroom instruction (section 12.1), not an individual approval. Bedrock stays the default.
- **Deviation: non-rostered contributor.** Codex authored Lambda proxy work under a documented human-approved scope and contributed separately pinned publication tooling. Independent integration and packaging evidence is available. [Phase 14 commit readiness](../docs/agent-runs/phase-14/commit-readiness.md)
- **Third parties.** Public scholarly metadata and benchmark questions leave AWS to Voyage and Anthropic ([threat-model.md](../docs/threat-model.md)).
- **Vendor host enforcement.** The vendor hosts are fixed in code. No network firewall enforces them.
- **Voyage limits.** The human confirmed 16M TPM / 2000 RPM, so the vector-load hold is lifted. The authorized vectors-only load succeeded.
- **Lambda concurrency.** No reservation (`-1`), because the account's unreserved concurrency is 10. Spend is bounded at application level and by the hard caps (contract v1.2).
- ER is not distributed, and its adjudicator does not use an LLM.
- No OpenSearch and no CI.
- The bridge measure is not betweenness.
- Release records are protected at filesystem level only.
- The hooks are best-effort static analysis ([docs/agents.md](../docs/agents.md) section 8).

## 24. Lessons learned

- Bounded caps had to be raised deliberately, with tests, once the real corpus was measured.
- Read-only quota checks found a hard blocker (Bedrock applied 0) before any spend.
- Strict hooks produce false positives that must be reported, never bypassed.

## 25. Reproduction and cleanup

See [reproducibility.md](../docs/reproducibility.md), [runbook.md](../docs/runbook.md) section 5 and the [submission and cleanup checklist](../docs/submission-checklist.md). The human approves and applies cleanup. Q-final received independent APPROVE for 0 adds, 3 updates, 79 deletions and no replacements, SHA-256 `d36d63286d8a1b2fde870e4ba3cd04bb3a73bd39c9d378415ab417d9c07794c9`. The two log groups slated for deletion were exported and verified privately. Q-final applied successfully with 0 added, 3 changed and 79 destroyed. The human operator verified all five shutdown targets at zero: running ECS tasks, active EMR clusters, Neptune writers, interface endpoint placements and internal load balancers. The post-quiesce inventory was recorded at 5:47:16 PM CST on November 30, 2026. Its private record matches SHA-256 `290967bca33cb29e130d81691509d6816d9c6093144b4b0da8e71a8bb38c7956`. Retained-state retirement and final costs remain pending. [Sanitized live evidence](../docs/agent-runs/phase-14/evidence/final-live/)


## 26. Verified live results and recovery

| Scope | Observation |
|---|---|
| EMR attempts 04 and 05 | Hadoop and ER completed in attempt 04. Attempt 05 used `spark-resume`, verified the existing Hadoop manifest and matching ER run, and completed Spark on YARN. Snapshot `course-bounded-af76fbf96e04bcd8`. Hadoop manifest SHA-256 `77c0eb01890c4cfe8e90a5a8b02b0fa4fcec0c4b5064597f593e506b97f30a56`. [Earlier attempts and recovery context](../docs/agent-runs/phase-14/evidence/README.md) |
| Artifact publication | `query`, `jobs` and `read` were independently checked against the REV5 tag. All three share ECR image digest `sha256:225305906790dad02190f779bb5b1fecfb4ee0bdbffd5dfc9ab086cf8dcfe054`. Verification tooling was pinned to `19a780cbf80b5131ad5f6ade61f8f6a9aad598c7`. See the publish record digest below. |
| Neptune load 01 | Exit 1 in 177,998 ms. The loader staged 34,348 vertices, 103,481 edges and 4,013 metrics. Neptune reported `LOAD_CANCELLED_DUE_TO_ERRORS`. Persistence remains unverified. Diagnostic tasks `:1` and `:2` both exited 0, but their CloudWatch response bodies contained `AccessDeniedException`. The `:2` response specifically reported a SigV4 signature mismatch. A local offline probe confirmed curl 7.81.0 in the exact REV5 image. Canonical query handling and signing on a nondefault port are possible factors requiring verification. The original import error remains unknown. No graph retry was authorized in this diagnostic round. See the load 01 record digest below. |
| Vectors-only load 02 | Exit 0 in 2,882,259 ms (48 min 2 s). Voyage `voyage-4-lite-256-v1` rendered and staged 11,832 documents and wrote 11,832 vectors. Zero skipped and zero failed. The application reported 11,832 embedding items. CloudWatch recorded 594 successful Voyage batch proxy invocations covering those 11,832 items and 2,647,450 tokens. [Provider usage](../docs/agent-runs/phase-14/evidence/final-live/provider-usage.json) The post-load vector index sample passed. Graph was outside this run's scope. See the load 02 record digest below. |
| R2 and staging | The human reports apply completed with 9 added, 3 changed and 10 destroyed. The plan preserved the REV5 artifact revision and used isolated IaC commit `770d91a32a328a11911372eec954d4ced366981e`, with explicit REST VPC Link `integrationTarget` and HTTP `200` method responses on all ten routes. Approved R2 SHA-256 `0163d33a8224b2a54eb5275fa7c066ed32aa60178f8bd040ccce21a9b5b2bead`. The live REST API has stage `v1` and all ten method paths. The 3:28:08 PM CST staging record confirms zero desired tasks for all three roles and matching ECR digests. |
| Runtime secrets and activation | At 3:49:48 PM CST, the metadata-only secrets check verified runtime secret initialization. The staging and secrets records reference R2. Isolated IaC `fa83c58d36691b30b16a3eb296fed8f0e5958fb6` aligned task definitions with the registered ECS form. Activation readiness passed at 3:56:24 PM CST under plan SHA-256 `baf0c9edcb1a2a4ddcf6d3751e5eb23b623638904bc3da455d853df2e5f31a49`. The 3:57:36 PM CST activation record confirms one desired task for each role and the verified REV5 digests. |
| Presenter CIDR recovery | The separate recovery plan retained REV5 and the corrected IaC revision. It planned one API deployment replacement, two in-place changes and no stateful changes. Plan SHA-256 `c8a9f4013d13abb0422fc244e9fd3efe73cafe8e4e9f7ee1d1e9c5d567dfea1b`. The subsequent live smoke confirmed readiness HTTP 200, submission 202, poll and result 200. The presenter address remains private. |
| First live semantic smoke | The job was submitted at 4:08:28 PM CST and reached `SUCCEEDED` at 4:09:41 PM CST. The result abstained with zero verified claims. The explain endpoint and all three evidence GETs returned HTTP 200 in read-only follow-up, and three persisted S3-backed text evidence items were verified. The final audit recorded `paper-abstract-v1`, `claude-haiku-5-5`, 818 input tokens and 172 output tokens. In that window CloudWatch recorded three successful Voyage calls and three successful Anthropic calls totaling 2,454 input and 447 output tokens for Anthropic. Attribution uses timing and the recorded job attempt count because the proxy logs lack a query ID. [Provider usage](../docs/agent-runs/phase-14/evidence/final-live/provider-usage.json) A local smoke-script jq error interrupted capture, and read-only follow-up recovered the evidence without another submission. [Sanitized proof](../docs/agent-runs/phase-14/evidence/final-live/) |
| Second live semantic smoke | The saved smoke ran from 4:23:36 to 4:24:15 PM CST. The two timestamps are 39 seconds apart and measure the smoke window. The application audit reports 2,067 ms for the recorded workflow execution. It retrieved one `paper-abstract-v1` evidence item. The final audit records one `claude-haiku-5-5` synthesis attempt with 449 input and 144 output tokens. In the wider smoke window CloudWatch recorded two successful Voyage calls and two successful Anthropic calls, totaling 898 input and 316 output tokens for Anthropic. Attribution of the additional calls is by time window. [Provider usage](../docs/agent-runs/phase-14/evidence/final-live/provider-usage.json) The result abstained with zero verified claims, and the smoke exited 70. Graph verification was outside scope. [Sanitized proof](../docs/agent-runs/phase-14/evidence/final-live/) |

Verified lineage:

- Hadoop `v1-f8b72ad454942739cf2952ac1df08ac886647ca565c5d3f38137d2dd2e8e54f2`
- Entity resolution `v1-32667f12829f4dc808814e1caace1b59096b10b9ac98786e90c11b12364903a9`
- Spark `v1-371912091f3f280bebefdd0225b234cb206aca196aefc38e01df0e1ff750fdf1`

The human approved the isolated recovery and vectors-only sequencing. This report includes only selected fields and the SHA-256 digests of the original operational records. The originals are kept private. The deploy-engineer or human can publish redacted copies under the project's existing process. [Redaction procedure](../docs/agent-runs/phase-14/evidence/README.md)

| Private original record | SHA-256 |
|---|---|
| `pipeline-p14-enriched-05-20261130T162313Z-75d0a9b549e0.json` | `967a69b3ed4582c9cbdce9b11d7b08dcb22e40af5df02ddf2051555e7b3adc76` |
| `publish-314d06450d6901efe6e79e4a7a51b5b9da0d1236-20261130T185840Z-e187c8ca2990.json` | `d81151129f86c02542e35a9e9756d775cb3f0059793f64f95909ffe11f7a7c1f` |
| `staging-314d06450d6901efe6e79e4a7a51b5b9da0d1236-20261130T212808Z-7cd1d4e9ba68.json` | `31d8c2e416e289a52e4d3f43faf6611046085677cca96a9bacdd4b185fbde029` |
| `secrets-314d06450d6901efe6e79e4a7a51b5b9da0d1236-20261130T214948Z-d72022472ea3.json` | `7fef6672744feb32c40e934b96c3ea3ce4cffb9e7ad9b9f71d108e2072cf359f` |
| `activation-readiness-314d06450d6901efe6e79e4a7a51b5b9da0d1236-20261130T215624Z-15490aaa1af4.json` | `9ffef84432b0cbdde74c181a94659574f78ec6a15459a425ca23a1169bd3a557` |
| `activation-314d06450d6901efe6e79e4a7a51b5b9da0d1236-20261130T215736Z-54393d9ee494.json` | `519d949fb0583a5f8b09f6d37e1c259a0e8276a3371d12d6c2d60bb3e720c903` |
| `load-p14-load-01-20261130T191730Z-81127fc4ff02.json` | `b71b52562458ea286f783606db7147b98a732f033c77fc984ac8bc4c4a1685d7` |
| `load-p14-load-02-20261130T203044Z-bbdbfad91395.json` | `795c2980d3493ecc736286987093917a7a807cfb24301dbd7128d8bd08cc6675` |

The separately approved emulator experiments are archived on branch `codex/aws-emulator-extra-credit` at commit `0c15d849d1209ede1a8955570e9ca8f4d3987ea4`. Its bonus report and demo instructions are under `docs/agent-runs/aws-emulator-extra-credit/`. Emulator observations are separate from the AWS results above.
