# Operations runbook

Status: Phase 17 draft (2026-11-29). **No deployment has taken place.** Every apply is run by the human. Operator scripts run only through their designated agent (deploy-engineer; experiment-engineer for `run-experiment.sh`; infra-engineer for `plan.sh` and `package.sh`) or the human. The usage lines below are copied from each script's `usage()` text. `scripts/check.sh --help` was replayed (exit 0). The other scripts could not be replayed by documentation-engineer: the guard denied it with `script-not-approved-for-agent`. All 11 scripts pass `bash -n`, run individually (exit 0, 2026-11-29).

Environment variable names only (never values): `AWS_PROFILE` (short-lived course credentials), `SCHOLARCHAIN_BUDGET_NAME`, `SCHOLARCHAIN_EXPECTED_ACCOUNT_ID` (optional), `SCHOLARCHAIN_SMOKE_TOKEN`, `SCHOLARCHAIN_SMOKE_READONLY_TOKEN`, and `JAVA_HOME` (JDK 17).

## 1. Deployment: the staged sequence

Source: [preparation.md](agent-runs/phase-14/preparation.md), "Staged deployment sequence". Each step needs its own human authorization.

| # | Step | Command |
|---|---|---|
| 1 | Package at the clean commit. **With the model proxy enabled, run this before course plan (a)**, once `lambdas/model-proxy/build.sh` exists, so the manifest records `modelProxy`. Do not rebuild the zip between plan and apply (section 6) | `scripts/package.sh --env local [--platform linux/amd64]` |
| 2 | Plan the foundation and staging stage; the human signs the checksum and applies | `scripts/plan.sh --env course --backend-config FILE --inputs FILE --out NEW.tfplan`, then a human `terraform apply` |
| 3 | Publish the images, then verify against the zero-task staging plan | `scripts/deploy.sh --env course --stage publish --plan FILE --plan-sha256 HEX --package-manifest FILE --max-run-cost-usd N`, then `--stage staging-verify` |
| 4 | Stage the inputs with `aws s3 cp --checksum-algorithm SHA256` (human), then run the pipeline on EMR | `scripts/run-bounded-pipeline.sh --env course --nonce ID --created-at YYYY-MM-DDTHH:MM:SSZ --approved-run --max-run-cost-usd N --sample-set enriched-2026-11-29` |
| 5 | Loader: Neptune bulk load and S3 Vectors ingestion. It invokes Titan V2 by default, or the Voyage embed proxy in the course configuration. Voyage limits are confirmed; the load needs deployment authorization (section 6) | `scripts/run-bounded-pipeline.sh --env course --stage load --nonce ID --created-at ... --pipeline-record reports/deployments/course/pipeline-....json --approved-run --max-run-cost-usd N` |
| 6 | The human initializes the two secrets out of band | `scripts/deploy.sh --env course --stage secrets-check --plan FILE --plan-sha256 HEX` |
| 7 | Activation plan with the real run IDs, then a human apply | `--stage activation-check --authorize-activation activate-<revision>-<16 hex> --max-run-cost-usd N`, then `--stage activation-verify` |
| 8 | Smoke test, archive the evidence, then quiesce | see sections 2 and 5 |

Blockers before step 1: the Bedrock applied quotas are 0 ([service-limits.md](service-limits.md)), so the course configuration uses the external-model proxy (section 6), whose function code is PENDING REVIEW; budget alerts were not configured at the time of the evidence; the operator identity permissions are not yet granted; a new plan is needed at the deployed commit.

## 2. Smoke tests

```text
scripts/smoke-test.sh --env local|emulator [--query-url URL] [--jobs-url URL] [--read-url URL] [--question TEXT] [--poll-seconds N]
scripts/smoke-test.sh --env course --base-url https://<id>.execute-api.us-east-1.amazonaws.com/v1 [--question TEXT] [--poll-seconds N]
```

The local defaults are `http://127.0.0.1:8080`, `:8081` and `:8082`. The test needs a token with Submit, Jobs and Read rights, and a read-only token for the 403 check. Live result: PENDING (live AWS).

## 3. Common failures

| Symptom | Likely cause | Action |
|---|---|---|
| Hadoop or Spark fails with `getSubject is not supported` | not JDK 17 (JDK 23 or 27 on the path) | set `JAVA_HOME` to Corretto 17 ([phase-13 agent-report.md](agent-runs/phase-13/agent-report.md)) |
| Local ER runs out of memory | default heap | the script passes `-J-Xmx6g`; the enriched set needs 6 to 8 GiB |
| `sample-set-required` (exit 64) | course pipeline run without `--sample-set` | add `--sample-set enriched-2026-11-29` |
| Course run refuses a staged object | size or SHA-256 mismatch, or the object was staged without `--checksum-algorithm SHA256` | re-stage the object (human) |
| Loader `vectors` step throttled | Bedrock applied quota 0 | quota increase (human, AWS Support) |
| `LOAD-RESULT` failure `load-cap` | corpus larger than `LOAD_MAX_VECTORS` | check the corpus size; the course cap is 12,000 |
| Pipeline record `manifests-missing`, exit 70 | an unreadable listing | inspect it; do not overwrite the record (records are create-only) |
| `deploy.sh` refuses the plan | `artifact_revision` differs from the checked-out commit | re-plan at the clean commit |

Exit codes ([`scripts/lib.sh`](../scripts/lib.sh)): 64 means a refused argument or usage error; 70 means a partial or failed run whose record was written.

## 4. Rollback and incident escalation

- Rollback is inspect or verify only: `scripts/rollback.sh --env course --mode inspect|verify --target-revision SHA --plan FILE --plan-sha256 HEX` (also `quiesce-inspect|quiesce-verify`).
- incident-responder writes the six-field recommendation under `docs/incidents/**`. The human approves the target. deploy-engineer independently verifies it against `reports/releases/**` and `reports/deployments/**`, then runs the approved procedure ([docs/agents.md](agents.md) section 5).
- Nobody authorizes destructive data repair autonomously. Escalate to the human architect through the orchestrator ([docs/agents.md](agents.md) section 6).
- Rehearsed rollback: PENDING (live AWS).

## 5. Evidence archive and cleanup

- Evidence archive: `scripts/archive-evidence.sh --env local|course [--plan-summary FILE --plan-sha256 HEX] [--cloudwatch-hours N]`.
- **Cleanup is human-only.** Every agent is blocked from running `scripts/cleanup.sh`.

```text
scripts/cleanup.sh --env course --mode inventory [--cost-explorer]
scripts/cleanup.sh --env course --mode quiesce --plan FILE --plan-sha256 HEX --confirm <mode>-<16 hex of plan sha256>-<last 4 of account ID>
scripts/cleanup.sh --env course --mode retire-retained --plan FILE --plan-sha256 HEX --confirm PHRASE --acknowledge-data-loss ADDRESS[,...]
```

After a quiesce, these resources remain (about $3-6 if kept to 2026-12-31): 2 KMS keys, 2 secrets, ECR images, S3, EFS and DynamoDB storage, and the dashboard ([preparation.md](agent-runs/phase-14/preparation.md)). The cleanup rehearsal and the before and after inventory are PENDING (human).

## 6. External model proxy (Voyage AI and Anthropic)

Sources: [model-proxy-contract.md](agent-runs/phase-14/model-proxy-contract.md), [fallback-integration-plan.md](agent-runs/phase-14/fallback-integration-plan.md) §5 and §7, [fallback-infra-report.md](agent-runs/phase-14/fallback-infra-report.md) "Open items", and [fallback-review-report.md](agent-runs/phase-14/fallback-review-report.md). Architecture: [architecture.md](architecture.md) section 3.1. **Nothing here has been run.** The commands below are copied from the evidence and were not replayed, because they are paid calls, AWS writes or human-only steps. The function code (`lambdas/model-proxy/**`, Codex) is imported; independent ScholarChain review and packaging verification are **PENDING**. Every live result is **PENDING**.

### 6.1 Before course plan (a) (human)

1. The account's `UnreservedConcurrentExecutions` is 10, so the course configuration sets `model_proxy_reserved_concurrency = -1` (contract v1.2). In the plan, check that both functions show `reserved_concurrent_executions = -1` (no reservation), never 0 or 2 ([service-limits.md](service-limits.md)).
2. Run `scripts/package.sh` with `lambdas/model-proxy/build.sh` present, so the zip and its `modelProxy` SHA-256 are in the package manifest. Without it, every course plan fails, including the foundation plan. **Do not rebuild the zip between plan and apply.** The plan's `source_code_hash` must match `modelProxy.sha256Base64`.
3. Set the runtime overlays to `runtime.embedding_revision = "voyage-4-lite-256-v1"`.

### 6.2 Setting the secret values out of band (human only)

Terraform creates `scholarchain-course/model/voyage-api-key` and `scholarchain-course/model/anthropic-api-key` **empty**. Each SecretString is the raw key. After the apply, the human sets each value in the Secrets Manager console, or with the form recorded in plan §5:

```text
aws secretsmanager put-secret-value --secret-id <secret name> --secret-string file:///dev/stdin
```

- Create the keys in the Voyage and Anthropic consoles yourself, and never share them.
- Never put a key in the repository, a shell argument, shell history, a log, a prompt or an agent session. Agents never read or set these values.
- On Anthropic, set a workspace or organization spend limit of about $5 if the console offers one. The funding is $5 prepaid with auto-reload off.
- A missing or empty secret makes the proxy return the error `config` (not retryable).

### 6.3 Voyage rate limits before the vector load

The human confirmed the higher Voyage limits for `voyage-4-lite` (16M TPM / 2000 RPM, contract v1.1 update), so the vector-load hold is lifted. The vector load (step 5) still needs deployment authorization. Do not run query-load experiments (≤ 6 concurrent) during a load (contract v1.2).

### 6.4 First connectivity smoke test (paid; separate human go-ahead)

The plan has one Voyage call with one text and one Anthropic call with a fixed prompt, with the token counts recorded (plan §7 step 5). Every live call needs separate human authorization. Result: **PENDING**.

### 6.5 After the experiments: revoke the keys and turn off the proxy (human)

1. Revoke both API keys in the Voyage and Anthropic consoles. This is the control for the residual risk that a loader run-task override can spend Voyage tokens ([threat-model.md](threat-model.md)).
2. Turn off the proxy. Set `enable_external_model_proxy = false` in the course configuration (an infra-engineer change), set `embedding_provider` and `synthesis_provider` back to `bedrock`, then plan, and the human applies after review. The resources in `model-proxy.tf` are created only when the switch is on, so the plan is expected to destroy the functions, their secrets and the Lambda interface endpoint. Confirm this from the plan's destroy list; it is UNVERIFIED until such a plan exists.
3. Remove the operator policy statement whose Sid starts with `RemoveAfterStepC` after step (c), as a separate item from the proxy.
4. Record what was revoked and when in the evidence. Status: **PENDING (human)**.
