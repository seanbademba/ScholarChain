# Submission checklist

## Final gates (README lines 2180-2190)

| Gate | Status | Owner |
|---|---|---|
| `sbt clean check` succeeds from a clean checkout | PENDING: last `sbt check` exit 0 with 525 tests at `d1ec696`; not yet run from a fresh clone | test-engineer |
| Terraform validates; the archived plan matches the deployed state | PENDING: fmt check replayed (exit 0); a re-plan at the deployed commit is needed | infra-engineer, human |
| README commands replayed | PARTIAL: validator, `check.sh --help`, `bash -n` and `terraform fmt -check` replayed; operator scripts not replayable by documentation-engineer | operators (deploy-engineer, experiment-engineer) |
| Bounded pipeline can be rerun | PARTIAL: local run evidence exists ([data-lineage.md](data-lineage.md)) | deploy-engineer |
| Query and evidence examples work | PENDING (live AWS; Bedrock quota 0; external-model path not live) | human, deploy-engineer |
| Final reviewer returns APPROVE | PENDING | code-reviewer |
| Cleanup rehearsed in a safe environment | PENDING | human |
| Release manifest complete | PENDING | deploy-engineer (`reports/releases/**`) |

## Submission logistics (README lines 3004-3024)

- [ ] Private repository URL. PENDING (human)
- [ ] Final tag and commit SHA. PENDING (human). Deadline conflict: the README states Wed 2026-11-25 23:00 CST; [phase-14 preparation.md](agent-runs/phase-14/preparation.md) records a human-confirmed Mon 2026-11-30 20:00 CST. Record the instructor-approved deviation. PENDING (human)
- [x] Every agent definition, `CLAUDE.md`, `docs/agents.md`, settings, hooks, commands, `.mcp.json` without secrets
- [x] "Reproducing the agentic workflow" instructions ([reproducibility.md](reproducibility.md), README overview)
- [ ] Phase evidence complete under `docs/agent-runs/` (gaps listed in [deliverables-index.md](deliverables-index.md) D03). PENDING (orchestrator)
- [ ] Demonstration video link. PENDING (human)
- [ ] Deployed application link, if still available. PENDING (live AWS)
- [x] Final report link: [reports/final-report.md](../reports/final-report.md) (draft)
- [ ] Archived experiment results. PENDING (experiment-engineer)
- [ ] Resource inventory and planned cleanup date. PENDING (human)
- [ ] Instructor-approved deviations: deadline; vector corpus size and composition; no OpenSearch. PENDING (human). The external-model providers follow the classroom instruction and the accommodations approved for classmates, not an individual approval (section below)
- [ ] Student name and university email in the README. PENDING (human)

## External-model fallback (2026-11-29)

Basis and choices: [final-report.md](../reports/final-report.md) section 12.1. Operations: [runbook.md](runbook.md) section 6.

| Item | Status | Owner |
|---|---|---|
| Basis recorded exactly as worded in [fallback-integration-plan.md](agent-runs/phase-14/fallback-integration-plan.md) §1: the classroom instruction and the accommodations for classmates; no individual-approval claim | DONE (final report §12.1) | documentation-engineer |
| Bedrock remains the default configurable provider | DONE in code and Terraform (defaults `bedrock`); documented | service-engineer, infra-engineer |
| Lambda proxy code `lambdas/model-proxy/**` (Codex) | Imported. Codex reports 23/23 Python tests, two byte-identical builds, zip 19,059,984 bytes, sha256 `8b422c27b82ac52c0bbbde786afa3bf5b6d36be5ec95efc45cc2ceb70ddf51e8`. **Independent ScholarChain review and packaging verification PENDING** | code-reviewer, human |
| Combined review of the fallback | Targeted re-review **APPROVE** ([fallback-review-report.md](agent-runs/phase-14/fallback-review-report.md)): 65 s timeout fix, jobs grant, `apache5-client` declared explicitly. 556 tests, marker 2026-11-30T04:48:04Z | code-reviewer |
| A1 loader execution role repair | Closed per review; not deployed | infra-engineer |
| Lambda quota deviation: unreserved concurrency 10, `model_proxy_reserved_concurrency = -1` (verified offline); check `reserved_concurrent_executions = -1` in the plan | Configured; plan check PENDING | infra-engineer, human |
| `scripts/package.sh` with the proxy builder before course plan (a); no rebuild between plan and apply | PENDING | infra-engineer, human |
| Runtime overlays use `voyage-4-lite-256-v1` | PENDING | human |
| Voyage limits confirmed (16M TPM / 2000 RPM) | DONE (human-confirmed, contract v1.1 update); the vector load still needs deployment authorization | human |
| `voyage-4-lite` support for 256 dimensions confirmed | VERIFIED (https://docs.voyageai.com/docs/embeddings, page dated 2026-08-10, per contract) | - |
| Secret values set out of band after the apply | PENDING | human |
| Connectivity smoke test (one Voyage and one Anthropic call) | PENDING (paid; separate go-ahead) | human, deploy-engineer |
| Live vector load, runtime answers and experiments with the external models | PENDING | deploy-engineer, experiment-engineer |
| Actual Anthropic, Voyage and proxy AWS spend recorded against the $25 gross ceiling | PENDING | human |
| Keys revoked and proxy turned off after the experiments | PENDING | human |
| Remove the `RemoveAfterStepC…` operator statement after step (c) | PENDING | human |
