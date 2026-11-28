# Phase 13 agent reports (orchestrator summary of final messages)

## A. build-engineer: reproducible packaging (STATUS: BLOCKED-ON, test timeout routed to hadoop-engineer)

- Files: new `project/Packaging.scala`; `build.sbt` changed: `assemblyRepeatableBuild := true` and a fixed entry timestamp (2010-01-01); new tasks `checkBaseImagePlatform` and `packageManifest`; `dockerBuildLocal` rewritten; new alias `packageAll`. The existing aliases `fmt`, `check`, `packageJobs` and `dockerLocal` are unchanged. No new plugins or dependencies.
- Interface:
  - `sbt packageAll` (= `packageJobs; services/assembly; dockerBuildLocal; packageManifest`).
  - Environment variables: `SCHOLARCHAIN_IMAGE_TAG` (`local` or a 40-hex SHA) and `SCHOLARCHAIN_IMAGE_PLATFORM` (`linux/amd64` by default, or `linux/arm64` for local use only). `JAVA_HOME` must be JDK 17.
  - Outputs: `target/package-manifest.json`, `target/package-manifest.sha256`, `target/docker-image.properties` and `target/docker-image-id.txt`.
- Image build: `docker buildx build --platform <p> --load --provenance=false --sbom=false` with `SOURCE_DATE_EPOCH` fixed. It never pushes. After the build, `docker image inspect` must report the requested OS and architecture. Before it, the base image index (read-only `imagetools inspect --raw`) must contain the requested platform.
- Verified:
  - Two `clean` rebuilds produced byte-identical jars:
    - hadoop `b892767e…d966`
    - entityResolution `b4575d7e…8c97`
    - sparkAnalytics `469f8554…b1f6`
    - services `10d9df51…0e6a`
  - `shasum -a 256 -c` passed 4/4.
  - The pinned base digest `eclipse-temurin:17.0.21.1_2-jre-jammy@sha256:0197d17e…a611` is an OCI index that includes linux/amd64.
  - The built image is linux/amd64 (inspect). `uname -m` inside it gave `x86_64` (`--network none`), and the JRE is openjdk 17.0.21.1.
  - `SCHOLARCHAIN_IMAGE_TAG=<HEAD sha> sbt packageAll` succeeded.
  - Disallowed platform and tag values were rejected.
- `sbt check` with JDK 17 exited 1 in two consecutive runs. One hadoop test, `DblpInputSuite` "a record that spans a split boundary…", exceeded munit's 30 s limit (35.2 s and 36.2 s) under concurrent suites. It passes alone (6/6). With the default Homebrew Java 27, Hadoop fails (`getSubject is not supported`), so check and package must use JDK 17.
- Limits: image reproducibility is not claimed (the RUN layer may vary). Determinism was shown only on this machine and JDK.

## B. infra-engineer: deployment automation (STATUS: BLOCKED-ON sbt availability)

- Files:
  - New: `scripts/lib.sh` (replaces the deleted `scripts/phase12-common.sh`), `check.sh`, `package.sh`, `run-experiment.sh`, `archive-evidence.sh`, `scripts/tests/env-matrix.sh`.
  - Modified: `plan.sh`, `deploy.sh`, `smoke-test.sh`, `run-bounded-pipeline.sh`, `rollback.sh`, `cleanup.sh`.
  - No changes to Terraform, Markdown, application source or `.github`. The optional workflow was skipped because the action SHAs could not be verified.
- Environment validation (`lib.sh`):
  - Exactly one `--env`/`--env=` from {local, emulator, course}.
  - Refused with exit 64 and `REFUSED <script> reason=<id>`: missing, repeated, empty, wrong case, unknown or `persistent`, `--`, `-e`, `--environment*`, other `--env*` spellings, a conflicting environment name in any other argument, control characters, unknown or positional arguments, and an environment the script does not support.
  - Exit codes: 64 usage, 65 isolation, 66 approval, 67 precondition, 69 unavailable, 70 failed, 75 timeout.
- Local and emulator isolation:
  - All `AWS_*` variables and `SCHOLARCHAIN_AWS_READONLY_PROFILE` are unset. Dummy credentials are set, the AWS config and credential files are `/dev/null`, and IMDS is disabled.
  - Only loopback endpoints are accepted. local defaults to `http://127.0.0.1:9`.
  - emulator accepts only the STS accounts 000000000000 and 123456789012.
- Course gates:
  - No endpoint overrides, us-east-1 only, and `TF_VAR_*`, `TF_CLI_*` and `TF_WORKSPACE` are refused.
  - The STS account must equal the Terraform account.
  - The approved plan SHA-256 must match, and so must the plan variables.
  - Spend gate: an existing budget (`SCHOLARCHAIN_BUDGET_NAME`) with credits excluded and a limit of at most 25 USD; actual spend plus the run cap must stay within it.
- Staged deployment (`deploy.sh`) runs these stages in order: `publish` (ECR, Phase 14 only), `staging-verify` (zero tasks), `secrets-check` (`describe-secret` only, never reads values), `activation-check` (needs a separate `--authorize-activation activate-<rev>-<sha16>` and the spend gate), then `activation-verify`. No script runs Terraform apply.
- `smoke-test.sh` (routes from `modules/services`):
  - health and readiness;
  - 401 for a missing or invalid token, and 403 when the read-only token posts a query;
  - a synchronous query with claims, then GET of an evidence link;
  - an asynchronous submit (202) with an Idempotency-Key: the replay returns the same jobId, and a different body with the same key returns 409; the job is polled to SUCCEEDED;
  - an expected 400 INVALID_REQUEST.
  - Gap: there is no local service start script.
- Rollback: the target must be an ancestor commit, the plan may change only ECS task definitions and services, and the target's images must match its own earlier publish record. Quiesce plans may only set desired count 0.
- Cleanup (human-only): `inventory` reports residual resources and an hourly cost estimate (Cost Explorer optional). `quiesce` and `retire-retained` require a prior archive, `--confirm`, and `--acknowledge-data-loss` for retained resources.
- Records are new files only, created under `set -C` with a single `>`, in `reports/deployments/<env>/` and `reports/releases/<env>/`. Experiment results go to `experiments/results/<id>/<run>/`.
- **`persistent` reconciliation (Part 2a):** script `--env course` maps to `course.tfvars`, `environment=course` and state key `scholarchain/course/...`. Identities, state paths and destroy behaviour are unchanged, `persistent.tfvars` is untouched, and `--env persistent` is refused. **Conflict for the human:** `foundation.tf` sets `protected = var.environment != "course"`, so course is the ephemeral profile. It has no DynamoDB, Neptune or ALB deletion protection, no Neptune final snapshot, 1-day backups and a 7-day secret recovery window. Matching persistent would change ratified course resources in place and add cost, so it was not changed. The scripts add an archive requirement, a data-loss acknowledgement and a final-snapshot warning instead.
- Verification:
  - `bash -n` on all 12 scripts: 0.
  - `scripts/check.sh --env local --scope static`: exit 0.
  - env matrix: 307 passed, 0 failed.
  - `terraform fmt -check`, backend-free validate, and `terraform test` (3/3) passed.
  - Not run: `sbt check`, `package.sh`, any plan or AWS call, and operator scripts end to end (guard-restricted).
  - The agent disclosed that it ran static-scope `check.sh` before the relay (no sbt, no build files touched).
- Follow-up: the "Availability" lines in `.claude/commands/deploy.md`, `rollback.md` and `run-pipeline.md` are stale. This is a factory-engineer item and is not changed in this phase.
