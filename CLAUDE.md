# ScholarChain - Project Memory

Shared memory for the orchestrator and every subagent. It holds project facts, conventions, and invariants only. It never holds one-run task details: those belong in the work order or in a `.claude/commands/*` template.

## Project identity

ScholarChain is a Scala 3, Hadoop, Spark, AWS, Graph-RAG system for scholarly collaboration intelligence. Its batch path is: DBLP plus additional datasets, then Hadoop MapReduce ingestion, then entity resolution, then a Spark temporal coauthorship graph and analytics, then storage (S3, Neptune, DynamoDB, S3 Vectors). Its runtime path is a multi-agent Graph-RAG query workflow behind RESTful microservices. The software is generated through the controlled agentic workflow defined here and in `docs/agents.md`. The human architect ratifies; agents propose and implement within their fences.

The authoritative specification is `README.md`. The authority matrix is in the README sections "Agent authority and ownership matrix", "Required factory artifacts", and "Required hook and permission behavior". The refined, authoritative ownership map is in `docs/agents.md`.

## Repository status and forward references

Until a phase delivers it, an artifact or command does not exist. Never claim it ran.

| Item | Delivered by | Status before then |
|---|---|---|
| `build.sbt`, `project/*`, `.scalafmt.conf`, `.gitignore` | Phase 2 (build-engineer) | absent; there is no build |
| `sbt check`, `sbt fmt`, `sbt packageJobs`, `sbt dockerLocal` aliases | Phase 2 (build-engineer) | not runnable |
| `markTestRun` task writing `.claude/.last-test-run` | Phase 2 (build-engineer) | marker absent means tests are unverified |
| Module source roots `modules/*` | Phase 2 skeleton; code from Phases 3-10 | absent |
| `infra/terraform/**` | Phase 12 (infra-engineer) | absent |
| `scripts/*.sh` (check, package, plan, deploy, rollback, smoke-test, run-bounded-pipeline, run-experiment, archive-evidence, cleanup) | Phases 12-13 (infra-engineer) | not runnable |
| Approved deployment environments | Human authorization 2026-11-27 (`docs/agent-runs/phase-12/environment-authorization.md`); factory amendment to the guard, pending ratification | Names approved: `local`, `emulator`, `course` (`persistent` is not approved), given only as `--env <env>`. Approving a name does not authorize deployment, AWS writes, Terraform apply, inference, provisioning or spending. Hooks run from disk, so the on-disk guard enforces the proposed `APPROVED_ENVS="local emulator course"` as soon as the file is saved. Procedurally it is not in force until human ratification and a session restart, and no operator script may be run before then. The Phase 12 scripts do not accept `--env` yet (Phase 13) |

## Module boundaries

Module directories map to sbt project names as follows. The sbt names are fixed by the Phase 2 work order.

| Directory | sbt project | Owner |
|---|---|---|
| `modules/core` | `core` | domain-engineer |
| `modules/hadoop` | `hadoop` | hadoop-engineer |
| `modules/entity-resolution` | `entityResolution` | entity-resolution-engineer |
| `modules/spark` | `sparkAnalytics` | spark-engineer |
| `modules/storage` | `storage` | storage-engineer |
| `modules/rag` | `rag` | rag-engineer |
| `modules/services` | `services` | service-engineer |

Module dependency graph: **ACCEPTED architectural direction (decision 2); Phase 2 implements and verifies in build.sbt.** It approves the direction, not an implementation. Until Phase 2 has implemented and verified it in `build.sbt`, no build enforces it. Any new edge needs a ratified amendment.

```text
core               <- (no internal dependencies)
hadoop             -> core
entityResolution   -> core
sparkAnalytics     -> core
storage            -> core
rag                -> core, storage
services           -> core, storage, rag
```

Boundary rules (accepted with the graph, decision 2):

- `core` holds shared domain records, stable identifiers, serialization contracts, and configuration contracts. It depends on no other module and on no Hadoop, Spark, or AWS SDK runtime.
- **Data-flow contracts.** All module communication uses explicit data-flow contracts. Hadoop and Spark communicate through shared data contracts only, never through direct implementation dependencies. Pipeline orchestration coordinates the stages.
- Batch modules (`hadoop`, `entityResolution`, `sparkAnalytics`) exchange data only through persisted datasets whose schemas live in `core`. They never depend on each other's code. Spark consumes Hadoop outputs; it does not reparse raw data.
- No module depends on `hadoop` or `sparkAnalytics`. Runtime modules never pull in Hadoop or Spark.
- `rag` reaches stores only through ports in `storage`. `services` composes the runtime and owns HTTP transport only.
- The graph must stay acyclic. Any new edge needs a ratified amendment.

## Commands

| Command | Purpose | Available |
|---|---|---|
| `sbt check` | Repository definition of done: format check, compile, tests, AWS-free contract tests, then `markTestRun` | Phase 2+ |
| `sbt Test/compile` | Compile all sources and tests | Phase 2+ |
| `.claude/hooks/validate-agent-files.sh --all` | Validate the agent control plane (read-only) | Phase 1+ (after ratification) |
| `scripts/plan.sh` | Terraform plan with checksum; never applies | Phase 13+ |
| `scripts/check.sh` | Full non-cloud validation | Phase 13+ |

## Definition of done

Work is done only when `sbt check` passes on the resulting tree (Phase 2+) and the test marker `.claude/.last-test-run` is newer than every changed source file. Before Phase 2 no test command exists. An agent that changes Scala or build sources before then cannot report COMPLETE. It must report `STATUS: BLOCKED-ON` (owner: build-engineer). The Stop and SubagentStop hooks enforce this.

## Architecture invariants

- **One owner per artifact.** Every artifact path has exactly one writer agent (see `docs/agents.md`). An agent asked to edit another owner's artifact declines and names the owner.
- **Feature tests for every behavior change.** No behavior change merges without a test that fails before and passes after. Module-local tests are written by the module owner. Cross-module and adversarial tests belong to test-engineer under `tests/**`.
- **Provenance for every data transformation and runtime claim.** Every transformation records its source dataset snapshot, run ID, and code version. Every graph element can locate its source record and pipeline run. Every runtime answer claim cites retrievable evidence.
- **All AWS infrastructure through Terraform.** infra-engineer authors it and prepares plans. **The human runs `terraform apply` after reviewing and approving the plan.** Agents never run `terraform apply` or `terraform destroy`, and no deployment script wraps or executes apply (decision 7).
- **No direct cloud-console mutation as an implementation path.** The console, ad-hoc CLI mutations, and CloudFormation/CDK side doors are not implementation paths. Everything real lives in the repository.
- **Deterministic, bounded defaults.** Capacity, corpus size, and concurrency default to bounded values. Expensive scale changes need human approval.

## Security invariants

- Secrets come only from AWS Secrets Manager at runtime, or from approved local placeholders that contain no real values. Never put secrets in source, config, prompts, logs, reports, or `.mcp.json`.
- Agents never read `.env*`, private keys, credential files, secret directories, or Terraform state. Test deny rules only with harmless fixtures.
- Do not name source packages or directories `secret`/`secrets`. The secret-path guard denies those paths.
- Least privilege applies to agent tools, MCP servers, IAM policies, and runtime roles alike.

## Agent workflow

- The main session is the orchestrator. It routes work, reads reports, and presents results. It does not perform a specialist's work inline. The ownership hook lets it write only `docs/agent-runs/**` evidence.
- Subagents do not invoke one another. All routing passes through the orchestrator.
- `CLAUDE.md`, `docs/agents.md`, `.claude/**`, and `.mcp.json` are constitutional. Only factory-engineer proposes changes. A change takes effect only after human ratification and a session restart.
- One phase uses one fresh orchestrator session and normally one commit, made by the human.
- `.claude/.last-test-run` is generated state written only by the Phase 2 `markTestRun` task after tests pass. No agent authors it.

@docs/agents.md
