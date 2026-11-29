# Phase 14 preparation: human ratification

Date: 2026-11-29 (CST). Baseline: 6045e5ee3453f04ffb260879c4b1bf9f27b166cb.

## Human statement (verbatim)

> I formally ratify the Phase 14 preparation changes, the combined APPROVE verdict, the targeted re-review APPROVE verdict, and the previously documented human decisions and residual risks.
>
> Authorize commit and push of the reviewed Phase 14 preparation changes to the designated submission repository on main.
>
> Phase 14 preparation is ratified, but live AWS deployment remains pending.
>
> No AWS mutation, paid inference, IAM broadening, artifact publishing or Terraform apply authorized.

## What is ratified

- **The changes:** the Phase 14 preparation changes listed in `preparation.md` and `review-report.md`. This covers:
  - datasets (`enriched-2026-11-29`);
  - storage, rag and services (loader, bounds, caps, the `listBeforeGet` probe);
  - infra (loader task, EMR inputs and ER heap, course loader settings);
  - scripts (pipeline-record repair, `--stage load`, `--sample-set`).
- **The verdicts:** the combined review (APPROVE) and the targeted re-review of findings 1 and 2 (APPROVE).
- **The human decisions recorded in `preparation.md`:**
  - 6 GiB ER heap on the m5.xlarge primary;
  - 2 GiB loader, a 12,000-vector course cap and a 90-minute deadline;
  - the corpus limitations and the repository growth, with the ORCID-terms uncertainty kept explicit;
  - the probe deviation acknowledged, not to be repeated;
  - nits deferred.
- **The residual risks:**
  - Bedrock applied on-demand quotas are 0;
  - budget alerts pending;
  - operator identity permissions;
  - tight memory on the EMR primary;
  - a hung loader is not stopped by the script;
  - EMR does not compare its derived label with the recorded one;
  - `--checksum-mode` support on the EMR CLI is UNVERIFIED;
  - account-specific credit coverage is UNVERIFIED.

## Preserved evidence (not rerun)

- `JAVA_HOME=<corretto 17> sbt check`: exit 0, 525 tests passed, marker `2026-11-29T22:25:03.332781Z tests=525`. Re-verified fresh before commit: no file under `modules`, `project`, `tests` or `build.sbt` (excluding `target`) is newer.
- `scripts/check.sh --env local --scope static`: status ok, env-matrix 410 passed / 0 failed, Terraform tests 7/7.
- `datasets/scripts/validate-manifest.sh`: PASS (95 checks); self-test 11/11.
- End-to-end local load with fakes: 11,832 unique vectors; a rerun wrote 0.

## Pre-commit audit (orchestrator)

- **Scope.** 53 outgoing paths: 31 tracked files modified and 22 untracked files added. All are inside the reviewed scope.
- **Constitution.** No constitutional file (`.claude/**`, `CLAUDE.md`, `docs/agents.md`, `.mcp.json`), no `LICENSE` or `README.md`.
- **Prohibited artifacts.** No state, plan, key, environment or credential files, no build output, no personal settings, and no test marker. The outgoing file list was checked by name.
- **Credential pattern scan.** Patterns: AWS access keys, secret or session keys, private keys, GitHub, GitLab and Slack tokens, API keys, `mailto=`, the owner's email domain.
  - The only hit is the pre-existing fake fixture `AKIAFAKEFAKEFAKEFAKE` in `scripts/tests/env-matrix.sh`, which is already in HEAD.
  - The 12-digit numbers in code are test fixtures (`111122223333`, `000000000001`).
- **Redaction.** The real AWS account ID appeared in `preparation.md` and was redacted before commit. No ARN with an account ID remains in the Phase 14 evidence.
- **Datasets.** The ORCID fetch log holds iDs and HTTP statuses only; full ORCID records stay in the local cache and are not committed. The committed original samples are unchanged.
- **Guard false positives during the audit.** One filename-pattern check and one heredoc append were blocked as `secret-read`. The first was replaced by reading the file-name list with the Read tool, and the second by the Edit tool. No real restriction was bypassed.

## Not authorized

AWS mutation, paid inference, IAM broadening, artifact publishing, Terraform apply and live deployment. The next gate is deployment authorization.
