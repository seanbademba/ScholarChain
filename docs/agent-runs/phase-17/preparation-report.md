# Phase 17 documentation preparation: documentation-engineer report (summary)

2026-11-29. No source code changed. Nothing ran on AWS. Live and human items are marked PENDING.

## Files
**Created:** `docs/` architecture, data-lineage, threat-model, service-limits, runbook, evaluation, demo-script, api-reference, deliverables-index, submission-checklist, reproducibility and tool-versions; `reports/final-report.md` (25 sections).

**Modified:** `README.md`, where a "Submission overview" was inserted after the title. The assignment specification is unchanged.

## Validation
- `bash -n` passed on all 11 `scripts/*.sh` and the two `infra/terraform/emr-*.sh`.
- `scripts/check.sh --help` exited 0.
- `validate-agent-files.sh --all` reported 287 PASS, 0 failures and 2 NOTE (floating MCP pins).
- `terraform fmt -check -recursive` exited 0.
- `sbt check` was not rerun. The docs cite the 525-test run at d1ec696.
- **The link check was NOT run.** The agent stopped at finalize. The `experiments/README.md` link target has existed since experiment-engineer finished.
- **Guard blocks, none retried:**
  - `script-not-approved-for-agent` for the other scripts' `--help`. Their usage text was copied from `usage()` instead.
  - `git-subagent-mutation` for `git tag --list`.
- **Guard false positives, each redone in an allowed form:** a grep pattern containing `->`, and `bash -n $f`.

## PENDING (human)
- Name and email placeholders.
- The **deadline deviation**: the README says 2026-11-25 23:00 CST, and the human confirmed 2026-11-30 20:00 CST.
- Instructor-approved deviations: vector corpus size and composition, no OpenSearch.
- Final tag, commit SHA, repository URL and instructor access.
- Gold labels.
- Bedrock quota.
- Budget alerts, operator identity, plan sign-off and applies.
- Demo video, cleanup rehearsal and resource inventory, actual costs.

## PENDING (live AWS)
- EMR run IDs and the course label.
- Neptune and S3 Vectors counts.
- Smoke test and query examples.
- Rollback evidence.
- Release manifest and deployment records.

## Evidence gaps noted under docs/agent-runs
- phase-06: no `prompt.md` or `human-gate.md`.
- phase-12 and phase-13: no `commit.txt`.
- phase-14: no `prompt.md`, `agent-report.md` or `human-gate.md`.

## Risks
- `docs/api-reference.md` lists where the implementation differs from the README contract: compound `analysis` and `retrieval` fields return 422, the error field is named `code`, and no OpenAPI file is committed.
- S3 Vectors availability in us-east-1 is UNVERIFIED in the documentation lookup.
- The ER metrics come from the earlier 702-work sample, not the enriched set.
