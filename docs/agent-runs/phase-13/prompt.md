# Phase 13 prompt and orchestration record

## Part 1. Human authorization (verbatim, 2026-11-27)

```text
HUMAN AUTHORIZATION — PHASE 13

Resume ScholarChain from the ratified, clean main checkpoint:

e08b0b30f6f89d19b44422e3d619702605c13841

Phase 12 and the environment configuration gate are complete. Do not reopen them.

Read CLAUDE.md, docs/agents.md, the Phase 13 work order, the Phase 12 human gate and the environment ratification records.

Execute Phase 13 according to the approved agent ownership and review workflow.

Required deliverables:

1. Reproducible build and packaging, immutable artifacts and container images with verified target-platform compatibility.

2. Complete deployment automation:
- check.sh
- package.sh
- plan.sh
- deploy.sh
- smoke-test.sh
- run-bounded-pipeline.sh
- run-experiment.sh
- archive-evidence.sh
- rollback.sh
- cleanup.sh

3. Strict independent script-level environment validation. Accept exactly one explicit environment argument using the ratified local, emulator or course names. Reject ambiguous, repeated, missing and conflicting values. Enforce credential isolation, endpoint validation and fail-closed behavior independently of the guard.

4. Reconcile persistent under the ratified Part 2a rules. Preserve durable state, resource identities and protection requirements. No blind renaming or destructive changes.

5. Implement staged deployment readiness: approved plan checksum, clean revision, account and region verification, zero-task staging, immutable artifacts, out-of-band secret initialization and separately authorized activation.

6. Provide bounded smoke tests covering authentication, authorization, idempotency, asynchronous lifecycle, evidence retrieval and readiness.

7. Provide safe rollback, quiescence, evidence preservation and cleanup procedures, including residual resource and cost reporting.

8. Run required local and non-cloud verification, independent review and owner-routed repairs. Archive prompts, commands, results, findings and limitations.

Use the existing agent ownership boundaries. Reuse completed evidence and avoid unnecessary historical audits, redundant test runs and additional agents.

Codex will independently conduct the AWS Emulator extra-credit experiments in a separate Git worktree. Do not modify or interfere with its workstream.

Preserve the $25 gross course budget and all existing security restrictions.

No real AWS writes, Terraform apply, provisioning, ECR uploads, paid inference, live deployment or destructive cleanup are authorized.

Phase 5 human gold evaluation, Phase 8 live vector ingestion and other live experiments remain pending.

Commit and push the completed Phase 13 implementation and evidence. Verify synchronization and stop at the human ratification gate.

Do not begin Phase 14.

Begin now.
```

## Part 2. Orchestrator observations at start

- Checkpoint: `main` at `e08b0b3`, clean tree. Codex worktree `~/.codex/worktrees/aws-emulator-extra-credit/ScholarChain` (branch `codex/aws-emulator-extra-credit`) is left untouched.
- Existing Phase 12 scripts: `plan.sh`, `deploy.sh`, `rollback.sh`, `smoke-test.sh`, `run-bounded-pipeline.sh`, `cleanup.sh`, `phase12-common.sh`. Missing: `check.sh`, `package.sh`, `run-experiment.sh`, `archive-evidence.sh`.
- Target-platform gap: the host is `arm64` and the local Docker daemon reports `linux/arm64`, while `infra/terraform/runtime.tf` declares ECS `cpu_architecture = "X86_64"`. `sbt dockerLocal` builds with no `--platform`, so its image would be arm64 and incompatible with the target.
- Tools present: docker (buildx 0.38.1), sbt, terraform, aws CLI, jq. `shellcheck` is absent.

## Part 3. Routing plan

| Step | Owner | Scope |
|---|---|---|
| 1 | build-engineer | Reproducible, platform-pinned packaging in `build.sbt` / `packaging/**` (linux/amd64 image, commit-derived tags, checksums) |
| 2 | infra-engineer | `scripts/**`: all ten scripts, independent `--env` validation, local/emulator isolation, `persistent` reconciliation (inspect and report), staged readiness, smoke, rollback, quiesce, cleanup |
| 3 | code-reviewer | Independent read-only review |
| 4 | owners | Routed repairs, if any |
| 5 | human | Ratification, after the orchestrator commits and pushes as authorized |
