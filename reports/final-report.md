# ScholarChain final report (DRAFT, 2026-11-29)

Author: **[STUDENT NAME — PENDING (human)]**, **[UNIVERSITY EMAIL — PENDING (human)]**

This draft is based on verified repository state at commit `d1ec696`, the uncommitted Phase 14 external-model fallback in the working tree (2026-11-29, section 12.1), and the evidence under `docs/agent-runs/`. **No live AWS deployment, live experiment, live model call or human gold labelling has taken place.** The sections that depend on them are marked `PENDING (live AWS)` or `PENDING (human)`. Links are relative to this file.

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

On the earlier sample: 702 works and 11,488 pairs. An independent recount of the DBLP pairs gave 5,694, equal to the job output ([phase-04 agent-report.md](../docs/agent-runs/phase-04/agent-report.md)). Phase 11 found that the input-record cap was not enforced; this was repaired and regression-tested. So far only LocalJobRunner has been used; the EMR run is PENDING (live AWS).

## 8. Entity resolution

Policy `er-policy-v1` combines hard rules, weighted features and thresholds (accept 0.92, reject 0.35). The LLM adjudicator is offline and always abstains. Silver evaluation, ORCID hidden: 1.0% false positives on 1,062 negatives (28.1% on same-name homonyms), precision 0.997, recall 0.127 and abstention 0.779. Leakage and base-rate caveats are disclosed ([evaluation.md](../docs/evaluation.md) section 3). ER runs on one JVM, so it is not distributed. Gold evaluation: PENDING (human).

## 9. Spark graph analytics

Spark builds a per-window CoauthorEdge graph from RDD joins and `reduceByKey`, and computes:
- distinct and weighted degree and team statistics;
- min-label components;
- coreness by peeling;
- label-propagation communities;
- the participation-coefficient bridge score;
- bounded BFS paths and temporal summaries.

Known-graph tests check exact answers. Enriched local run for 2019-2024: 4,013 researchers, 19,709 coauthor edges and 412 communities. The distributed EMR run is PENDING (live AWS).

## 10. Storage architecture

| Store | Role |
|---|---|
| S3 | immutable `<zone>/v1/<runId>/` lake |
| Neptune | openCypher bulk load, read-only runtime role |
| DynamoDB | RunLedger, ArtifactRegistry, QuerySession, EvidenceBundle, EntityLinkCache, service state |
| S3 Vectors | 5 cosine indexes |

All writes are immutable by key ([modules/storage/README.md](../modules/storage/README.md)). An end-to-end local load with fakes wrote 34,348 vertices, 103,481 edges and 11,832 vectors, and the rerun wrote 0. The live load is PENDING (live AWS).

## 11. S3 Vectors and OpenSearch

Embeddings go to 5 indexes (researcher, community, paper, path, topic-institution), all with 256 dimensions. Titan Text Embeddings V2 is the default provider. The course configuration selects Voyage `voyage-4-lite` at 256 dimensions instead (section 12.1). Keys hash the document type, document ID and model version, so Voyage vectors (`voyage-4-lite-256-v1`) and Titan vectors never share a key. The S3 text checksum is verified on retrieval. The course cap is 12,000 vectors. The measured corpus is 11,832 documents, which meets the README's 10,000 minimum. **OpenSearch is not implemented.**

## 12. Runtime agents

`CollaborationWorkflow` runs: planner, resolver, metrics, paths, communities, semantic context, evidence builder, synthesis and claim verifier. Synthesis uses Bedrock Converse by default, or Anthropic through the model proxy (section 12.1). The model can only copy certified claims with evidence IDs. Ambiguous names cause abstention. Local tests use stub models. Live behaviour is PENDING (live AWS). The Bedrock applied quota is 0, and no live Voyage or Anthropic call has been made.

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
- Terraform: `infra/terraform/model-proxy.tf`, behind `enable_external_model_proxy`. `terraform test` 16 passed, 0 failed ([fallback-infra-report.md](../docs/agent-runs/phase-14/fallback-infra-report.md)). Not planned against the account and not applied.
- Scala: `ModelProxy.scala` and the provider selection in `ServiceMain` and `SnapshotLoad`. Tests: 556; the test marker reads `2026-11-30T04:48:04.875603Z tests=556`.
- Review: the combined review returned REQUEST_CHANGES; the **targeted re-review returned APPROVE** (2026-11-29, [fallback-review-report.md](../docs/agent-runs/phase-14/fallback-review-report.md)):
  - Socket timeout: an Apache5 client with a 65 s socket timeout, with a test. The MEDIUM finding is closed.
  - Jobs grant: jobs and query invoke both functions on exact ARNs, matching contract v1.1.
  - LOW: `apache5-client` is now declared explicitly in `build.sbt`.
- **Lambda proxy code (`lambdas/model-proxy/**`, Codex): imported. Independent ScholarChain review and packaging verification PENDING.** Codex reports 23/23 Python tests, two byte-identical builds, a zip of 19,059,984 bytes with sha256 `8b422c27b82ac52c0bbbde786afa3bf5b6d36be5ec95efc45cc2ceb70ddf51e8`, `anthropic==2.14.0` and 16 hash-pinned dependencies ([requirements.lock](../lambdas/model-proxy/requirements.lock)). These are Codex's claims; ScholarChain has not yet verified them. Codex is not a rostered agent; its code enters the repository only through the human's commit after independent review ([codex-work-order.md](../docs/agent-runs/phase-14/codex-work-order.md)).
- Live results (connectivity smoke test, vector load, runtime answers): **PENDING**.

## 13. Microservices and API

There are three roles, `query`, `jobs` and `read`, each deployable separately from one artifact. The API has versioned routes, typed errors, idempotency keys, async jobs, health and readiness checks, bearer digests and scoped rights ([api-reference.md](../docs/api-reference.md)).

## 14. Terraform architecture

The Terraform has a private VPC with no NAT, interface endpoints, API Gateway to an internal ALB, ECS Fargate, EMR with managed scaling 2-4, Neptune, S3, DynamoDB, S3 Vectors, EFS, Step Functions, SQS with a DLQ, KMS, a budget and CloudTrail vector events. The Phase 14 fallback adds `model-proxy.tf`: two non-VPC Lambda functions, two secrets created empty, and a Lambda interface endpoint. It also adds the loader execution role ([fallback-infra-report.md](../docs/agent-runs/phase-14/fallback-infra-report.md)).

The ratified plan had 214 adds and 0 destroys, SHA-256 `34a621d3…6efb`. trivy reported 0 Critical, 4 High, 1 Medium and 19 Low, each with a disposition ([phase-12 verification.md](../docs/agent-runs/phase-12/verification.md)). Apply: PENDING (human).

## 15. Automation

Source-controlled scripts: `check`, `package`, `plan`, `deploy` (staged, never wraps apply), `smoke-test`, `run-bounded-pipeline`, `run-experiment`, `archive-evidence`, `rollback` and `cleanup` (human-only). `check.sh --env local --scope static`: env-matrix 410/0, Terraform tests 7/7. Two clean rebuilds produced byte-identical jars ([phase-13 agent-report.md](../docs/agent-runs/phase-13/agent-report.md)). See [runbook.md](../docs/runbook.md) and [reproducibility.md](../docs/reproducibility.md).

## 16. Security and threat model

See [threat-model.md](../docs/threat-model.md).

## 17. Elasticity experiments

PENDING (live AWS; experiment-engineer, [experiments/README.md](../experiments/README.md)).

## 18. Retrieval and answer evaluation

PENDING (live AWS). Only interface-level synthetic tests exist.

## 19. Agentic factory evaluation

- 525 tests at `d1ec696`.
- Independent code-reviewer verdicts in every phase with a review report.
- Recorded REQUEST_CHANGES loops, for example Phase 1 round 5 and the Phase 14 pipeline repair round 1.
- Recorded process deviations: an unshown probe in Phase 14, and scratch experiments run before the print-before-run rule.
- Guard false positives were recorded and worked around only by alternative tools, never by bypassing a real restriction.

Quantitative factory metrics are PENDING (orchestrator).

## 20. Cost analysis

Estimate: about $3.85-5.10 for the Phase 14 window, about $7-11 with retention, and about $9-15 with Phase 15. All figures are gross, before credits, under a $25 ceiling ([phase-14 preparation.md](../docs/agent-runs/phase-14/preparation.md)). Recorded spend was $0 when checked. Actual costs: PENDING (human).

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

No incident reports exist under `docs/incidents/`. A live failure and recovery run is PENDING (live AWS).

## 22. Threats to validity

- Silver labels and tuning leakage.
- A venue-skewed sample.
- Linear yield extrapolation.
- Local-only measurements.
- A single machine for the determinism checks.

## 23. Limitations

- Not deployed.
- **Deviation: external models.** The course configuration uses Voyage and Anthropic instead of Bedrock. The basis is the classroom instruction (section 12.1), not an individual approval. Bedrock stays the default.
- **Deviation: non-rostered contributor.** The Lambda proxy code was written by Codex outside the agent roster and is imported. Independent ScholarChain review and packaging verification are PENDING.
- **Third parties.** Public scholarly metadata and benchmark questions leave AWS to Voyage and Anthropic ([threat-model.md](../docs/threat-model.md)).
- **Vendor host enforcement.** The vendor hosts are fixed in code. No network firewall enforces them.
- **Voyage limits.** The human confirmed 16M TPM / 2000 RPM, so the vector-load hold is lifted. The load still needs deployment authorization.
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

See [reproducibility.md](../docs/reproducibility.md) and [runbook.md](../docs/runbook.md) section 5. Cleanup is human-only.
