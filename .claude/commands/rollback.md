---
description: Route a human-approved ScholarChain rollback to deploy-engineer (incident-responder recommends, the human approves, deploy-engineer verifies the target and executes)
argument-hint: <environment> <approved-target-revision-or-release> <reason / incident-id>
---

# /rollback

**Flow:** `incident-responder` recommends, then the **human approves**, then `deploy-engineer` independently verifies the target and executes.

**Responsible agent:** `deploy-engineer` is the single executor of `scripts/rollback.sh`. `incident-responder` prepares the recommendation and never executes it. Orchestrator: do not roll back inline.

**Arguments:** `$ARGUMENTS` (environment, the human-approved target prior revision or release record, reason or incident ID).

**Availability:** `scripts/rollback.sh` is delivered in Phases 12-13. Approved environments are ratified after Phase 13. Until then this command ends with `STATUS: BLOCKED-ON` (human architect).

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
3. The environment is in the ratified approved list.
4. **Terraform apply and destroy stay human-only.** If the rollback needs infrastructure changes, stop and escalate. The human reviews the plan and runs the approved apply. `scripts/rollback.sh` must not wrap or execute `terraform apply` or `destroy`, and the guard blocks it if it does.

## Autonomous action limits

The agent MAY:
- independently verify the approved target read-only. The target must exist in `reports/releases/**` or `reports/deployments/**`, and its revision or image digest must match. If it does not verify, stop with `BLOCKED-ON`;
- run `scripts/rollback.sh <environment> ...` exactly as documented, to the verified target only;
- run `scripts/smoke-test.sh` to verify;
- inspect state read-only (describe/list/get, logs, metrics).

The agent MUST NOT:
- choose or change the rollback target;
- restore, delete, or repair data, or change schemas. **Neither agent may independently authorize destructive data repair;**
- change IAM, KMS, networking, or scaling;
- run `scripts/cleanup.sh`, ad-hoc cloud mutations, or any destructive command;
- retry a failed rollback more than once without human approval.

## Work order to issue

Use the deploy-engineer agent to roll back environment `<environment>` to the human-approved target `<approved-target-revision-or-release>` because `<reason / incident-id>`. Independently verify the target read-only first. Execute only `scripts/rollback.sh` and `scripts/smoke-test.sh`, then verify the restored revision read-only. Create the deployment record as a new file under `reports/deployments/` with the exclusive-create `--create-record` helper (stage the content in scratch space first; never use `Write` on a record path and never overwrite a record), and return the standard report. Escalate anything outside the limits above as `STATUS: BLOCKED-ON` (human architect).

**Post-gate:** smoke tests pass on the restored revision, and the incident report (if any) is updated by `incident-responder`.
