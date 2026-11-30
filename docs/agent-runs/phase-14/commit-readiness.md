# Phase 14 fallback and Phase 16/17 preparation: commit readiness

Orchestrator, 2026-11-30 (CST). Baseline HEAD `78a94227f596324de96a9885e0db26a2d93031df`. Nothing is committed, pushed or deployed. No paid call or AWS mutation has been made.

## Verdicts
| Scope | Verdict | Evidence |
|---|---|---|
| Scala, build, Terraform and scripts for the fallback | APPROVE after the targeted re-review (timeout fix, jobs grant v1.1, explicit apache5-client) | `fallback-review-report.md` |
| `lambdas/model-proxy/**` integration | **APPROVE** for the submission scope (final integration re-review) | `model-proxy-integration.md`, this file |
| Phase 16/17 documents and experiments | Earlier audit: honest, links resolve, no fabricated results. The final wording passes are complete. | `phase-17/review-report.md` |

## Tests on the outgoing tree
- `sbt check`: exit 0, **556 tests**. Marker `2026-11-30T04:48:04.875603Z tests=556`, newer than every Scala, build, `modules` and `tests` source.
- Terraform model_proxy tests: 11/0, course concurrency -1. The full Terraform suite passed 16/0 before the -1 change.
- env-matrix: 412/0.
- Python proxy: 23/23. Two byte-identical builds. Zip sha256 `8b422c27b82ac52c0bbbde786afa3bf5b6d36be5ec95efc45cc2ceb70ddf51e8`, base64 `i0IsJ7gqxSwLu954avo79bbTa+Xsle/EXMLOtw3fUeg=`, 19,059,984 bytes.

## Residual risks (accepted or open)
- **`lambdas/**` ownership** is a recorded human/Codex exception for this submission. The test gate does not cover it; the check.sh gate does. A factory-engineer amendment is needed after submission.
- **Live behaviour is unverified:** the Lambda, the vendors and the private endpoint. The SDK compatibility rests on the Codex Docker evidence.
- **Lambda pool:** no reservation (-1). The bounds are application-level (contract v1.2).
- **Voyage overage:** at most about $1.8 per load in the theoretical worst case. Anthropic is hard-capped at $5.

## Commit contents
- Every modified and untracked path in `git status`, **including `lambdas/model-proxy/` (9 files)** and `infra/operator/`.
- **Not** `target/`, which is gitignored.
- The orchestrator runs the outgoing secret and account-ID scan when the commit is authorized.

## Deployment prerequisites, in order
1. **Commit and push**, with human authorization. That commit is `REV`, and HEAD stays fixed until quiesce.
2. **Clean packaging:** `scripts/package.sh` without `--allow-dirty`. Confirm `modelProxy.sha256Base64` = `i0IsJ7gq…fUeg=`.
3. **Operator role:** create it from `infra/operator/operator-{policy,trust}.json` with the real account and `REV` filled in locally. Never commit them.
4. **Overlays:**
   - private overlays D, A and Q use `runtime.embedding_revision = "voyage-4-lite-256-v1"`;
   - `enable_external_model_proxy = true`.
5. **Plan (a) foundation, then review it:**
   - both functions show `reserved_concurrent_executions = -1`;
   - both `source_code_hash` values equal the manifest base64;
   - the add/change/destroy counts and IAM.

   Then the **human applies**.
6. **Put the two secret values** out of band, after the secrets exist.
7. **Staged sequence** per `deployment-handover.md`: (c) → (d1) → (e) → (d2) → (b) → (f) → (g) → (h).
   - **One authorized paid smoke test** (1 embed and 1 synthesis) before (f).
   - No query-load experiments during the load.
8. **After the experiments:**
   - disable the proxy and runtime;
   - revoke the vendor keys;
   - terminate EMR and Neptune per the runbook;
   - record the actual spend.
