---
description: Route a human-approved ScholarChain rollback to deploy-engineer (incident-responder recommends, the human approves, deploy-engineer verifies the target and executes)
argument-hint: --env <local|emulator|course> <approved-target-revision-or-release> <reason / incident-id>
---

# /rollback

**Flow:** `incident-responder` recommends, then the **human approves**, then `deploy-engineer` independently verifies the target and executes.

**Responsible agent:** `deploy-engineer` is the single executor of `scripts/rollback.sh`. `incident-responder` prepares the recommendation and never executes it. Orchestrator: do not roll back inline.

**Arguments:** `$ARGUMENTS` (`--env <env>` with `<env>` one of `local`, `emulator`, `course`; the human-approved target prior revision or release record; reason or incident ID).

**Environment contract.** The environment is passed to every script only as one explicit `--env <env>` (or `--env=<env>`). The guard refuses a missing, repeated, unknown or expandable environment argument, including a repeat carried by a multi-line command, by `xargs` or by a command substitution. It cannot see arguments added by other indirect means (for example `find -exec`, `parallel` or a wrapper script), so the Phase 13 scripts must refuse a repeated `--env` themselves. The approved names are `local`, `emulator` and `course` (human authorization 2026-11-27); `persistent` is not approved, and its reconciliation with `course` stays in Phase 13. `APPROVED_ENVS="local emulator course"` in `.claude/hooks/guard-dangerous.sh` is a proposal pending human ratification and a session restart. Approving a name does not authorize a rollback, deployment, AWS writes, Terraform apply, inference, provisioning or spending.

**Availability:** the Phase 12 `scripts/rollback.sh` does not accept `--env` yet. The `--env` contract is delivered by infra-engineer in Phase 13. Until then, and until the environment gate is ratified, this command ends with `STATUS: BLOCKED-ON` (human architect).

## Gates (all required before invoking deploy-engineer)

1. **Recommendation.** An incident-responder rollback recommendation exists and fills all six fields:
   - severity and incident description;
   - evidence and likely root cause;
   - affected resources;
   - proposed rollback target;
   - expected impact and risks;
   - required human approval.
   A rollback without an incident may skip the recommendation only with an explicit human instruction that names the target.
2. **Human approval.** The human approved the rollback target: a prior revision or image digest recorded in `reports/releases/` or `reports/deployments/`. Human approval is required for every high-impact action.
3. The environment is in the ratified approved list (`local`, `emulator` or `course`).
4. **Terraform apply and destroy stay human-only.** If the rollback needs infrastructure changes, stop and escalate. The human reviews the plan and runs the approved apply. `scripts/rollback.sh` must not wrap or execute `terraform apply` or `destroy`, and the guard blocks it if it does.

## Autonomous action limits

The agent MAY:
- independently verify the approved target read-only. The target must exist in `reports/releases/**` or `reports/deployments/**`, and its revision or image digest must match. If it does not verify, stop with `BLOCKED-ON`;
- run `scripts/rollback.sh --env <env> ...` exactly as documented, to the verified target only;
- run `scripts/smoke-test.sh --env <env> ...` to verify;
- inspect state read-only (describe/list/get, logs, metrics).

The agent MUST NOT:
- choose or change the rollback target;
- restore, delete, or repair data, or change schemas. **Neither agent may independently authorize destructive data repair;**
- change IAM, KMS, networking, or scaling;
- run `scripts/cleanup.sh`, ad-hoc cloud mutations, or any destructive command;
- retry a failed rollback more than once without human approval.

## Work order to issue

Use the deploy-engineer agent to roll back `--env <env>` to the human-approved target `<approved-target-revision-or-release>` because `<reason / incident-id>`. Independently verify the target read-only first. Execute only `scripts/rollback.sh` and `scripts/smoke-test.sh`, then verify the restored revision read-only. Create the deployment record as a new file under `reports/deployments/` with the exclusive-create `--create-record` helper (stage the content in scratch space first; never use `Write` on a record path and never overwrite a record), and return the standard report. Escalate anything outside the limits above as `STATUS: BLOCKED-ON` (human architect).

**Post-gate:** smoke tests pass on the restored revision, and the incident report (if any) is updated by `incident-responder`.
