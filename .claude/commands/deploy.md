---
description: Route an approved ScholarChain deployment to deploy-engineer (approved scripts, approved environment, human-applied Terraform)
argument-hint: --env <local|emulator|course> <commit-sha> <plan-checksum>
---

# /deploy

**Responsible agent:** `deploy-engineer`. Orchestrator: do not deploy inline.

**Arguments:** `$ARGUMENTS` (`--env <env>` with `<env>` one of `local`, `emulator`, `course`; commit SHA; approved plan checksum).

**Environment contract.** The environment is passed to every script only as one explicit `--env <env>` (or `--env=<env>`). The guard refuses a missing, repeated, unknown or expandable environment argument, including a repeat carried by a multi-line command, by `xargs` or by a command substitution. It cannot see arguments added by other indirect means (for example `find -exec`, `parallel` or a wrapper script), so the Phase 13 scripts must refuse a repeated `--env` themselves. The approved names are `local`, `emulator` and `course` (human authorization 2026-11-27); `persistent` is not approved, and its reconciliation with `course` stays in Phase 13. `APPROVED_ENVS="local emulator course"` in `.claude/hooks/guard-dangerous.sh` is a proposal pending human ratification and a session restart. Approving a name does not authorize deployment, AWS writes, Terraform apply, inference, provisioning or spending.

**Availability:** the Phase 12 `scripts/deploy.sh` and `scripts/smoke-test.sh` do not accept `--env` yet. The `--env` contract is delivered by infra-engineer in Phase 13. Until then, and until the environment gate is ratified, this command must end with `STATUS: BLOCKED-ON` (human architect). It cannot succeed.

## Gates (all required before invoking the agent)

1. **The human applies first.** A human has reviewed the plan (add/change/destroy counts, stateful replacements, IAM changes, cost) and has run the approved `terraform apply` personally. No agent runs `terraform apply` or `terraform destroy`. `scripts/deploy.sh` never wraps or executes apply or destroy. It performs only the approved post-apply deployment and verification steps, and the guard blocks any script that contains apply or destroy.
2. The human confirmed the plan checksum, target AWS account and Region, cost bounds, and the environment, and the environment is in the ratified approved list (`local`, `emulator` or `course`) and gave a separate go-ahead for this deployment.
3. Clean working tree at the approved commit.
4. Code review APPROVE for the commit being deployed.

## Work order to issue

Use the deploy-engineer agent to deploy commit `<commit-sha>` with `--env <env>` and approved plan checksum `<plan-checksum>`. It must:
- pass the environment to each script only as `--env <env>`;
- refuse a dirty tree, and record commit SHA, plan checksum, account, Region, and environment;
- execute only approved source-controlled scripts (`scripts/deploy.sh`, then `scripts/smoke-test.sh`);
- never edit Terraform, scripts, or application source;
- verify deployed image digests and task revisions using read-only inspection;
- on smoke-test failure, collect evidence and stop: the rollback target needs human approval before `/rollback`;
- create the deployment record and verification evidence as new files under `reports/deployments/`, and the release manifest under `reports/releases/` when the work order asks for it. Use the exclusive-create `.claude/hooks/guard-dangerous.sh --create-record <path> --from <scratch file>` helper, never overwrite a record, then return the standard report.

**Post-gate:** smoke tests pass, digests match the commit, no critical alarm is active, and the human records the result in the phase evidence.
