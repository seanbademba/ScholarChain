# ScholarChain 20/20 rubric tracker

Source: README "Evaluation rubric" (README.md:3025-3044), "Evaluation deductions" (3046+), "Minimum acceptance criteria", "Baseline submission" and "Required test inventory". Deadline: **Wednesday 2026-11-25, 23:00 CST** (README "Submission logistics"). Only a commit or tag created before then is graded.

Status values: NOT STARTED, IN PROGRESS, VERIFIED (tested, evidence archived). Points "secured" means verified evidence exists in the repository, not a grader's decision.

Last updated: 2026-11-24 ~00:05 CST, after Phase 2 verification.

## Summary

| # | Category | Pts | Status | Secured | At risk | Critical dependency |
|---|---|---:|---|---:|---:|---|
| 1 | Agentic factory and reproducibility | 3.0 | IN PROGRESS: Phases 0-2 have evidence; replay instructions missing | 0 | 3.0 | Per-phase evidence, README replay section, every phase gated |
| 2 | Dataset engineering | 1.0 | NOT STARTED | 0 | 1.0 | Phase 3 (dataset-engineer) |
| 3 | Hadoop MapReduce | 2.0 | NOT STARTED (toolchain verified: Hadoop 3.4.2 smoke test) | 0 | 2.0 | Phase 3 contracts, then Phase 4; **EMR run needs AWS** |
| 4 | Entity resolution | 1.5 | NOT STARTED | 0 | 1.5 | Phase 4 outputs, gold set; LLM abstention needs Bedrock |
| 5 | Spark graph analytics | 3.0 | NOT STARTED (toolchain verified: Spark 3.5.8 on Scala 3/JDK 17 smoke test) | 0 | 3.0 | Phase 4/5 outputs; **distributed run needs EMR + A1** |
| 6 | Storage architecture | 1.5 | NOT STARTED | 0 | 1.5 | **Neptune, DynamoDB, S3 Vectors: AWS** |
| 7 | Runtime agentic collaboration analysis | 2.0 | NOT STARTED | 0 | 2.0 | Storage ports; **Bedrock for LLM/embeddings** |
| 8 | Microservices and APIs | 1.0 | NOT STARTED | 0 | 1.0 | rag + storage; 3 deployable services |
| 9 | Terraform and cloud security | 1.5 | NOT STARTED | 0 | 1.5 | **Terraform CLI + AWS account** |
| 10 | Build and deployment automation | 0.5 | IN PROGRESS: `sbt check` works | 0 | 0.5 | scripts/** (Phase 13) |
| 11 | Elasticity, observability, resilience | 1.0 | NOT STARTED | 0 | 1.0 | **Deployed EMR/ECS, measured scale-out/in** |
| 12 | Evaluation | 1.0 | NOT STARTED | 0 | 1.0 | Every upstream output |
| 13 | Documentation and demonstration | 1.0 | NOT STARTED | 0 | 1.0 | Working system, video |
| | **Total** | **20.0** | | **0** | **20.0** | |

## Zero-grade gates (README "Minimum acceptance criteria")

The core grade is zero unless all of these exist. They come before any polish:

1. Real DBLP records processed.
2. At least 3 additional real datasets linked.
3. Hadoop MapReduce does the initial distributed processing.
4. Spark consumes Hadoop outputs and does graph analytics.
5. The graph is loaded into **Neptune**.
6. Operational state is in **DynamoDB**.
7. (Baseline) **S3 Vectors** stores and retrieves real embeddings, at least 3 deployable runtime services exist, a runtime query answers with evidence IDs, and unsupported claims are rejected.

Items 5-7 cannot be met without an AWS account, so AWS access is the critical path for the whole grade, not an optional extra.

## Per-category detail

### 1. Agentic factory and reproducibility (3.0)
- **Required:** orchestrator and subagent model, one-writer ownership, hooks, permissions, reports, repair loops, human gates, every agent submitted, exact replay instructions.
- **Have:** the Phase 0-1 constitution (ratified and committed). Phase 2 prompt, test and review evidence. Hooks enforcing ownership and the test gate (seen live during Phase 2).
- **Missing:** `agent-report.md`, `review-report.md`, `test-report.md`, `human-gate.md` and `commit.txt` for Phases 2-17; the README "Reproducing the agentic workflow" section; replay of one bounded phase; Check 5 is recorded as FAIL (accepted limitation).
- **Evidence:** `docs/agent-runs/phase-NN/*`, commit hashes, replay instructions tested by someone else.
- **Deduction risks:** reports claiming unrun tests (-2), no reviewer/test separation (-1.5), missing replay (-2).

### 2. Dataset engineering (1.0)
- **Required:** DBLP plus at least 3 real linked datasets (recommended: OpenAlex, ORCID, Crossref or Semantic Scholar), a manifest, licenses, checksums, schemas, bounded scripts.
- **Missing:** all of it (`datasets/**`).
- **Evidence:** `datasets/dataset-manifest.yaml`, checksums, bounded samples, license records.
- **Deduction risks:** DBLP not processed (-5); fewer than 3 enrichments (-2).

### 3. Hadoop MapReduce (2.0)
- **Required:** distributed parsing, normalization, researcher/work blocking, author-team extraction, coauthor-pair preparation (including large teams), counters, rejects, tests, an **EMR run**.
- **Missing:** all jobs. A local run is possible with the LocalJobRunner; the EMR run needs AWS.
- **Deduction risks:** replaced by a local loop (-3); coauthor pairs wrong for large teams (-2).

### 4. Entity resolution (1.5)
- **Required:** researcher and work identity resolution, uncertainty, a versioned policy, LLM abstention, a gold set, metrics, error analysis.
- **Missing:** all of it. The gold set needs human labels (human-authored, disclosed).
- **Deduction risk:** no evaluated identity resolution (-2).

### 5. Spark graph analytics (3.0)
- **Required:** a temporal weighted graph, distinct and weighted degree, team-size metrics, components, paths, communities, a bridge measure, k-core, temporal analysis, tests, **distributed execution**.
- **Have:** the toolchain proven locally (Scala 3 closures serialize through RDDs).
- **Open compatibility risk:** A1, our own Spark 3.5.8 (Scala 2.13 build) on EMR's YARN, is UNVERIFIED. EMR's own Spark is Scala 2.12.
- **Deduction risks:** analytics collected to one process (-3); missing metrics (-2).

### 6. Storage architecture (1.5)
- **Required:** S3, Neptune, DynamoDB, S3 Vectors, provenance, idempotency.
- **Deduction risks:** Neptune absent (-2), S3 Vectors absent (-2).

### 7. Runtime agentic collaboration analysis (2.0)
- **Required:** typed planning, researcher resolution, graph metrics, paths, communities, semantic context, an evidence bundle, synthesis, verification, abstention.
- **Deduction risks:** LLM claims without evidence IDs (-3); verifier ceremonial (-1.5).

### 8. Microservices and APIs (1.0)
- **Required:** versioned APIs, typed errors, idempotency, health, async jobs, security, tests; at least 3 independently deployable services.

### 9. Terraform and cloud security (1.5)
- **Required:** reproducible IaC, least privilege, encryption, bounded capacity, a validated plan, safe stateful resources. The human runs apply.
- **Deduction risk:** Terraform missing or incomplete (-2.5).

### 10. Build and deployment automation (0.5)
- **Required:** source-controlled check, plan, deploy, smoke, bounded-pipeline, experiment, archive and cleanup scripts.
- **Deduction risk:** scripts missing or README commands failing (-2).

### 11. Elasticity, observability, resilience (1.0)
- **Required:** measured scale-out and scale-in, dashboards, failure recovery, cost evidence.
- **Deduction risk:** no measured elasticity (-1.5).

### 12. Evaluation (1.0)
- **Required:** separate identity, graph, retrieval, answer, performance and factory evaluations with raw evidence.

### 13. Documentation and demonstration (1.0)
- **Required:** a reproducible README, replay instructions, the report (`reports/final-report.md`), a runbook, diagrams, a video, and the student's oral command of the system.

## Cross-cutting requirements

- **At least 25 meaningful tests** (-2 otherwise). Current count: 7 (Phase 2 toolchain smoke tests; these count weakly, so meaningful application tests are still needed).
- Phase 2: build foundation approved by code-reviewer (round 2) and by the human (2026-11-24). Ledger, graph and zero-test guards verified, including a negative run.
- AWS: $25 hard ceiling. Temporary NAT gateway approved for design only (not for creation). Cost plan in `aws-cost-plan.md`.
- Logging and trace IDs (-1). No hardcoded buckets, endpoints, account IDs or model IDs (-1).
- Cloud resources cleaned up, with inventory evidence (-2). No secrets committed (-4).

## Machine and account prerequisites (observed 2026-11-24)

| Tool | Status | Needed for |
|---|---|---|
| JDK 17 (Corretto), sbt | installed, verified | everything |
| AWS CLI | **MISSING** | Phases 12-15, the read-only AWS MCP |
| Terraform | **MISSING** | Phase 12 |
| Docker | **MISSING** | images for ECS Fargate services, the dockerLocal alias, GitHub/Terraform MCP |
| AWS account, region, budget, read-only and deploy profiles | **UNKNOWN: human** | Neptune, DynamoDB, S3 Vectors, EMR, Bedrock |
| Bedrock model access (LLM and embeddings) | **UNKNOWN: human** | Phases 5, 8, 9 |
| Hardware | 18 GB RAM, 11 cores, 92 GB free | bounded local runs |

## Execution order (dependencies and points)

1. Close Phase 2 (review verdict, evidence, human gate and commit).
2. **In parallel, human:** AWS account, region and budget decision; install the AWS CLI, Terraform and Docker; Bedrock model access.
3. Phase 3: core contracts (domain-engineer) and dataset manifest plus bounded samples (dataset-engineer). Disjoint files.
4. Phase 4: Hadoop jobs on the DBLP sample (LocalJobRunner first).
5. Phase 6: Spark analytics on Hadoop outputs (local), ahead of full entity resolution.
6. Phase 5: entity resolution, minimal evaluated version with a small human-labelled gold set.
7. Phases 7-10: storage adapters, RAG, 3 services, giving a local end-to-end slice.
8. Phases 12-14: Terraform, scripts, human apply, deploy, EMR run (this also tests A1).
9. Phases 15-17: elasticity experiment, evaluation, documentation, video, tag, cleanup.
