---
description: Run a bounded ScholarChain data pipeline (Hadoop then entity resolution then Spark then load) through approved scripts via deploy-engineer
argument-hint: --env <local|emulator|course> <dataset-manifest-entry / snapshot> <bound>
---

# /run-pipeline

**Responsible agent:** `deploy-engineer` executes `scripts/run-bounded-pipeline.sh`. Pipeline logic belongs to the module owners (hadoop-engineer, entity-resolution-engineer, spark-engineer, storage-engineer). The script is authored by `infra-engineer`.

**Arguments:** `$ARGUMENTS` (`--env <env>` with `<env>` one of `local`, `emulator`, `course`; dataset snapshot or manifest entry from `datasets/dataset-manifest.yaml`; bound such as max records or partitions).

**Environment contract.** The environment is passed to the script only as one explicit `--env <env>` (or `--env=<env>`). The guard refuses a missing, repeated, unknown or expandable environment argument, including a repeat carried by a multi-line command, by `xargs` or by a command substitution. It cannot see arguments added by other indirect means (for example `find -exec`, `parallel` or a wrapper script), so the Phase 13 scripts must refuse a repeated `--env` themselves. The approved names are `local`, `emulator` and `course` (human authorization 2026-11-27); `persistent` is not approved, and its reconciliation with `course` stays in Phase 13. `APPROVED_ENVS="local emulator course"` in `.claude/hooks/guard-dangerous.sh` is a proposal pending human ratification and a session restart. Approving a name does not authorize a pipeline run, deployment, AWS writes, Terraform apply, inference, provisioning or spending.

**Availability:** the Phase 12 `scripts/run-bounded-pipeline.sh` does not accept `--env` yet. The `--env` contract is delivered by infra-engineer in Phase 13. Before then, and until the environment gate is ratified, local bounded runs happen inside module phases (for example Phase 4 via `sbt`), and this command ends with `STATUS: BLOCKED-ON` (human architect).

## Gates

1. The dataset snapshot is recorded in the manifest with license and checksum (dataset-engineer).
2. The bound is explicit and within the human-approved cost limits. No unbounded run.
3. The environment is in the ratified approved list (`local`, `emulator` or `course`), and a human applied the infrastructure (no agent runs `terraform apply` or `destroy`).
4. The script is approved and source-controlled. The guard blocks scripts that wrap Terraform apply/destroy or destructive cloud calls.
5. EMR capacity comes only from reviewed Terraform or managed-scaling configuration. Direct scale-out or termination commands are blocked.

## Work order to issue

Use the deploy-engineer agent to run `scripts/run-bounded-pipeline.sh --env <env> ...` for `<snapshot>` with bound `<bound>`. Record dataset snapshot, run IDs, configuration, output locations, counters, and failures. Do not modify scripts, Terraform, or code. Create the run record as a new file under `reports/deployments/` only with the exclusive-create helper: stage the content in scratch space (`$TMPDIR` or `/tmp`), then run `.claude/hooks/guard-dangerous.sh --create-record reports/deployments/<name> --from <absolute scratch file>`. Never use `Write` or `Edit` on a record path (both are denied) and never overwrite a record. Return the standard report.

**Post-gate:** outputs exist at run-ID-scoped paths, counters are reported, and failed records are not discarded.
