# Deliverables index

Deliverables D01-D20 are from README "Required deliverables". Status values: **READY** (evidence in the repository), **PARTIAL** (local evidence only, or a documented gap), **PENDING** (with the owner who resolves it).
See the [sanitized Phase 14 live evidence](agent-runs/phase-14/evidence/final-live/) for publication, activation and both semantic outcomes.

| ID | Deliverable | Path | Status |
|---|---|---|---|
| D01 | Private Git repository | repository URL; tag | PARTIAL: tag and instructor access PENDING (human) |
| D02 | Agentic constitution | `CLAUDE.md`, [docs/agents.md](agents.md), `.claude/agents/` (18), `.claude/settings.json`, `.claude/hooks/` (5), `.claude/commands/` (5), `.mcp.json`, [tool-versions.md](tool-versions.md) | READY (validator 0 failures, 2026-11-29) |
| D03 | Agent run evidence | `docs/agent-runs/phase-00` … `phase-14` | PARTIAL: phase-06 lacks prompt.md and human-gate.md; phase-12 and phase-13 lack commit.txt; phase-14 lacks prompt.md, agent-report.md and human-gate.md (it has preparation.md and ratification.md); phases 15-17 PENDING (orchestrator) |
| D04 | Deterministic build | `build.sbt`, `project/`, `.scalafmt.conf` | READY (`sbt check` 525 tests) |
| D05 | Dataset package | `datasets/` | READY ([phase-14 preparation.md](agent-runs/phase-14/preparation.md): manifest validation 95 checks) |
| D06 | Hadoop package | `modules/hadoop` | READY: distributed EMR Hadoop output verified and reused for attempt 05 |
| D07 | Entity-resolution package | `modules/entity-resolution`, [er-evaluation-final.md](agent-runs/phase-05/er-evaluation-final.md) | PARTIAL: ER completed 591,954 decisions on EMR. Gold labels are pending and LLM adjudication remains offline |
| D08 | Spark package | `modules/spark` | READY: Spark completed on EMR/YARN in attempt 05 using verified upstream artifacts |
| D09 | Storage package | `modules/storage` | PARTIAL: 11,832 live vectors written and index-sampled. Neptune load failed, with persistence unverified |
| D10 | Runtime analysis package | `modules/rag`, `prompts/` | PARTIAL: two live semantic paths retrieved evidence and invoked Anthropic. Both abstained with zero verified claims. Graph-backed answers remain pending |
| D11 | Microservices package | `modules/services`, [api-reference.md](api-reference.md) | PARTIAL: three ECS roles activated behind API Gateway. Limited live HTTP behavior verified. Graph-backed end-to-end success remains pending |
| D12 | Terraform package | `infra/terraform/`, [phase-12 verification.md](agent-runs/phase-12/verification.md) | READY: R2 applied and activation verified at REV5, using the separately pinned recovery IaC revision |
| D13 | Automation scripts | `scripts/` | READY (`bash -n` all pass); CI workflow not implemented |
| D14 | Deployment package | `reports/releases/`, `reports/deployments/` | PARTIAL: live publication, staging, activation and limited smokes verified. Release manifest and final review pending |
| D15 | Experiment package | [experiments/README.md](../experiments/README.md), `load-tests/` | PARTIAL: bounded pipeline, loader and smoke measurements available. Load and elasticity experiments pending |
| D16 | Evaluation package | [evaluation.md](evaluation.md) | PARTIAL: silver/local results and live smoke outcomes are recorded. Gold ER, graph-backed answer quality and full performance evaluation are pending |
| D17 | Documentation package | README, [architecture](architecture.md), [lineage](data-lineage.md), [threat model](threat-model.md), [limits](service-limits.md), [runbook](runbook.md), [evaluation](evaluation.md), [API](api-reference.md), [reproducibility](reproducibility.md), [demo](demo-script.md) | DRAFT READY (final review PENDING, code-reviewer) |
| D18 | Final report | [reports/final-report.md](../reports/final-report.md) | READY for independent review. Live results, recovery decisions and remaining limitations documented |
| D19 | Demonstration video | link | PENDING (human) |
| D20 | Cleanup evidence | `scripts/cleanup.sh --mode inventory` output | PARTIAL: Q-final independently approved and two affected log groups exported and verified privately. Quiesce apply and post-cleanup inventory pending (human) |
