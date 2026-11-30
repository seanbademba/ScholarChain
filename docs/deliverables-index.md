# Deliverables index

Deliverables D01-D20 are from README "Required deliverables". Status values: **READY** (evidence in the repository), **PARTIAL** (local evidence only, or a documented gap), **PENDING** (with the owner who resolves it).

| ID | Deliverable | Path | Status |
|---|---|---|---|
| D01 | Private Git repository | repository URL; tag | PARTIAL: tag and instructor access PENDING (human) |
| D02 | Agentic constitution | `CLAUDE.md`, [docs/agents.md](agents.md), `.claude/agents/` (18), `.claude/settings.json`, `.claude/hooks/` (5), `.claude/commands/` (5), `.mcp.json`, [tool-versions.md](tool-versions.md) | READY (validator 0 failures, 2026-11-29) |
| D03 | Agent run evidence | `docs/agent-runs/phase-00` … `phase-14` | PARTIAL: phase-06 lacks prompt.md and human-gate.md; phase-12 and phase-13 lack commit.txt; phase-14 lacks prompt.md, agent-report.md and human-gate.md (it has preparation.md and ratification.md); phases 15-17 PENDING (orchestrator) |
| D04 | Deterministic build | `build.sbt`, `project/`, `.scalafmt.conf` | READY (`sbt check` 525 tests) |
| D05 | Dataset package | `datasets/` | READY ([phase-14 preparation.md](agent-runs/phase-14/preparation.md): manifest validation 95 checks) |
| D06 | Hadoop package | `modules/hadoop` | PARTIAL: EMR run PENDING (live AWS) |
| D07 | Entity-resolution package | `modules/entity-resolution`, [er-evaluation-final.md](agent-runs/phase-05/er-evaluation-final.md) | PARTIAL: gold labels PENDING (human); LLM adjudicator offline |
| D08 | Spark package | `modules/spark` | PARTIAL: distributed run PENDING (live AWS) |
| D09 | Storage package | `modules/storage` | PARTIAL: live load PENDING (live AWS); OpenSearch not implemented |
| D10 | Runtime analysis package | `modules/rag`, `prompts/` | PARTIAL: live Bedrock PENDING (quota 0) |
| D11 | Microservices package | `modules/services`, [api-reference.md](api-reference.md) | READY locally; deployment PENDING |
| D12 | Terraform package | `infra/terraform/`, [phase-12 verification.md](agent-runs/phase-12/verification.md) | READY (plan ratified; a re-plan at the deployed commit PENDING, human) |
| D13 | Automation scripts | `scripts/` | READY (`bash -n` all pass); CI workflow not implemented |
| D14 | Deployment package | `reports/releases/`, `reports/deployments/` | PENDING (deploy-engineer, after live deployment) |
| D15 | Experiment package | [experiments/README.md](../experiments/README.md), `load-tests/` | PENDING (experiment-engineer, live AWS) |
| D16 | Evaluation package | [evaluation.md](evaluation.md) | PARTIAL |
| D17 | Documentation package | README, [architecture](architecture.md), [lineage](data-lineage.md), [threat model](threat-model.md), [limits](service-limits.md), [runbook](runbook.md), [evaluation](evaluation.md), [API](api-reference.md), [reproducibility](reproducibility.md), [demo](demo-script.md) | DRAFT READY (final review PENDING, code-reviewer) |
| D18 | Final report | [reports/final-report.md](../reports/final-report.md) | DRAFT with PENDING sections |
| D19 | Demonstration video | link | PENDING (human) |
| D20 | Cleanup evidence | `scripts/cleanup.sh --mode inventory` output | PENDING (human) |
