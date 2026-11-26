# Proposed Phase 13 work order

**Execution prerequisite:** Phase 12 human ratification and separate authorization for Phase 13. This is a checkpoint handoff. Terraform apply, paid operations, and Phase 14 are outside this work order.

Assign `infra-engineer` as sole writer of `scripts/**` and optional `.github/**` workflow wrappers. Assign `code-reviewer` for an independent, read-only gate. Reuse Phase 12 scripts, accepted verification and existing module contracts. Follow [README Phase 13](../../../README.md#phase-13-create-reproducible-build-deployment-and-experiment-automation), [control-plane instructions](../../../CLAUDE.md) and [deployment controls and record ownership](../../agents.md). Route defects outside infrastructure ownership through the orchestrator.

| Work | Required behavior |
| --- | --- |
| Check | Fail nonzero on agent constitution/JSON or hook syntax failures, scalafmt, sbt test compilation and tests, contracts, schemas, shell syntax, and Terraform fmt/validate. Validate from a clean checkout. |
| Package | Build Hadoop/Spark artifacts, the ER artifact needed by the bounded workflow, and the required service images. Record SHA-derived image tags and content checksums. |
| Plan | Reuse visible authenticated planning and capture target account/Region, commit, saved-plan checksum, add/change/destroy summary, IAM and stateful actions. Keep the raw saved plan protected outside version control. |
| Deploy and rollback | Refuse a dirty checkout and require the approved checksum. README's deployment step means **invoke the approved post-apply path** under decision 7. The human applies separately. Verify exact immutable image digests/revisions and document rollback. |
| Smoke and bounded pipeline | Verify health/readiness, a real bounded collaboration query, claim evidence, idempotency and an expected error path. Submit only the approved bounded Hadoop/Spark path and record snapshot, run IDs, configuration and output locations. |
| Experiment and archive | Run approved manifests only and capture commit, timestamps, limits, Region and metric locations. Archive test reports, plan hash, image digests, manifests, CloudWatch exports, experiment outputs and release metadata in approved versioned evidence locations. |
| Cleanup | Inventory targets and retained evidence, require distinct human approval, and preserve state, logs and final reports per policy. Reuse the course quiesce and retained-state paths. |

Ratify environment names and the invocation convention with the human before enabling any execution guard. Changes to `APPROVED_ENVS` belong to the applicable authority, separate from this work order. Enforce strict mode, bounded cloud timeouts, safe idempotent retries, greppable markers, explicit exit codes and no secret output. Scripts invoked by `deploy-engineer` write only new records under `reports/deployments/**` or `reports/releases/**` using the approved exclusive-create mechanism, with temporary files in `$TMPDIR`.

Run every authorized non-destructive script in bounded non-production and archive actual commands, environment variable names, exits, outputs, approvals and rollback behavior. Completion requires a clean-checkout non-cloud replay, reproducible authenticated plan hash, fail-closed deployment approval, a real bounded collaboration smoke result, and the same documented commands for the final demo. Record credential, environment or live gates as pending when they cannot be exercised. Obtain independent review and stop for the human gate.
