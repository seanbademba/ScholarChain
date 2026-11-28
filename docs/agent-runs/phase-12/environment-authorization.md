# Environment configuration gate (between Phase 12 and Phase 13)

**Human-authored. Recorded verbatim by the orchestrator on 2026-11-27.** This record does not begin Phase 13.

## Part 1. Human authorization (verbatim)

```text
HUMAN AUTHORIZATION — ENVIRONMENT CONFIGURATION

Docker Desktop, Docker Compose, uv and uvx are now installed and verified. All four project MCP servers are connected.

I approve the following environment names:
- local: local development and testing.
- emulator: isolated AWS Emulator testing for the extra-credit workstream.
- course: real AWS course infrastructure in us-east-1.

Use --env <env> as the explicit environment argument, preserving existing script contracts where required.

Authorize factory-engineer to make the narrowly scoped APPROVED_ENVS guard change according to the constitution.

Environment approval does not authorize deployment, AWS writes, Terraform apply, inference, resource provisioning or spending.

Ensure local and emulator execution cannot accidentally target real AWS services. Preserve all existing authorization and security safeguards.

Archive the human authorization and report the exact changes, verification results and whether a session restart is required.

CORRECTIONS TO RECOVERED CONTEXT:
- Phase 12 removed the external ACM certificate and manually supplied KMS key prerequisites.
- Terraform manages both KMS keys and the two Secrets Manager metadata records.
- Actual secret values must be initialized separately before workload activation.
- Official deadline: Monday, November 30, 2026, at 8 PM CST.
- Internal completion target: Sunday evening.
- Preserve the $25 gross spending ceiling before credits.
- Preserve the AWS Emulator +5 percentage-point extra-credit workstream.

Do not begin Phase 13 implementation yet. Stop after the environment configuration gate.
```

## Part 2. Orchestrator observations at authorization time (pre-change repository state, commit e6a5dff)

- `.claude/hooks/guard-dangerous.sh` line 46: `APPROVED_ENVS=""` (every operator-script execution blocked, `environment-not-approved`).
- `env_arg_of` (guard) accepts `--env`, `--env=`, `--environment`, `--environment=`, `-e`, and otherwise falls back to the first non-option positional word.
- Existing Phase 12 scripts take no `--env` argument. `deploy.sh` and `rollback.sh` read the environment from Terraform outputs; `plan.sh` and `deploy.sh` accept `course` or `persistent`. `persistent` is **not** among the human-approved names.

## Part 2a. Human decision on `persistent` (verbatim, 2026-11-27)

```text
Keep the approved environment names exactly local, emulator and course.

Do not approve persistent as a fourth environment.

During Phase 13, inspect the existing persistent environment semantics and reconcile them with the approved course environment. Preserve durable data, Terraform state, resource protection and staged cleanup behavior.

Do not blindly rename or remove persistent if doing so could change resource identities, state paths or destruction behavior. Report any such conflicts for human approval.

Continue the current factory-engineer amendment and mandatory independent review. Stop at the environment configuration ratification gate.

Do not start Phase 13 yet.
```

## Part 2b. Human authorization of targeted repairs (verbatim, 2026-11-27)

Issued after the code-reviewer REQUEST_CHANGES (minor) verdict in `environment-gate-review-report.md`.

```text
HUMAN AUTHORIZATION — TARGETED ENVIRONMENT GATE REPAIRS

Authorize factory-engineer to resolve all three low findings from the independent review and the existing medium shell-wrapper safety loophole in one bounded repair round.

Specifically:
- Correct documentation to reflect actual hook enforcement.
- Reject ambiguous or expandable arguments that could bypass environment validation.
- Strengthen local/emulator endpoint, profile, credential and AWS executable checks.
- Close the shell-wrapper environment-assignment loophole without weakening existing safety rules.
- Update the three stale deploy, rollback and run-pipeline command files to match the approved explicit --env contract.

Preserve all existing ownership, permission prompts, human-only cleanup rules, destructive-operation restrictions and approved environment names.

Keep persistent reconciliation within Phase 13. Defer AWS MCP migration until after submission.

Run focused regression tests covering the reported findings and existing safety rules. Test dangerous command strings only as inert guard inputs; never execute them.

Obtain one mandatory independent review of the repaired diff.

USAGE OPTIMIZATION:
- Reuse existing reports and review evidence.
- Limit agent context to the affected files and findings.
- No comprehensive repository audit.
- No full application test suite.
- No unrelated refactoring or additional agents.

Archive the repairs, focused verification results and independent verdict.

No AWS operations, deployment, provisioning, inference or Terraform apply.

Do not start Phase 13. Stop at the human ratification gate.
```

## Part 2c. Human authorization of Option A (verbatim, 2026-11-27)

Issued after the code-reviewer re-review verdict REQUEST_CHANGES (minor) in `environment-gate-review-report-02.md`.

```text
HUMAN AUTHORIZATION — OPTION A

Authorize one narrowly scoped repair for the two remaining low-severity findings: newline continuation and xargs argument injection.

Preserve all existing security restrictions, ownership boundaries and approved environment names.

Run focused regression tests and one brief independent review of the two repairs. Reuse existing verification evidence; do not repeat the full audit or application test suite.

Archive the repair evidence, final diff checksum and reviewer verdict.

Do not perform AWS operations or begin Phase 13. Stop for final human ratification.

Conserve usage and avoid unrelated changes.
```

## Part 3. Routing

factory-engineer, for the guard amendment only. code-reviewer for an independent read-only check. Agent reports and results are appended below or in `environment-gate-report.md`.
