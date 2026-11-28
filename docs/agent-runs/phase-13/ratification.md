# Phase 13: human ratification

**HUMAN RATIFIED on 2026-11-28** at commit `5ecbe819bbc512ad0b10c825a117406505365d76`, which `main`, `origin/main` and GitHub `main` all point to.

## Ratification (verbatim)

```text
HUMAN RATIFICATION — PHASE 13

Ratify the independently approved Phase 13 implementation at commit 5ecbe819bbc512ad0b10c825a117406505365d76.

Accept the existing course and persistent Terraform protections, subject to the reviewed cleanup safeguards and evidence preservation requirements.

Preserve all documented limitations, including the unexplained safety flag, untested clean-tree commit-SHA packaging path and pending live verification.

Carry forward the missing pipeline record finding as a required repair before any course pipeline execution.

PERMISSION AMENDMENT:

Accept the two read-only Docker inspection wildcard patterns in principle.

Before applying the amendment, verify that removing blanket Ask rules does not leave unlisted sensitive sbt or Docker operations without mandatory approval.

Use supported permission semantics, preserve existing security hooks and deny rules, and address JDK 17 shell configuration without weakening protections.

Return the final minimal amendment for approval. Do not repeat the Phase 13 review or full application test suite.

Record the requirement for a custom $25 gross-spend budget excluding credits and refunds.

Do not start Phase 14 or perform real AWS operations yet.
```

## Recorded decisions

1. **Terraform protections accepted as they are.** The `protected = var.environment != "course"` profile in `foundation.tf` is kept. These cleanup safeguards apply:
   - an archive for the current revision, newer than the latest deployment record, must exist before quiesce or retire;
   - every data loss must be acknowledged exactly;
   - log groups are durable;
   - a Neptune removal without a final snapshot raises a warning.
2. **Limitations preserved** (see `human-gate.md` and `review-report.md`):
   - the unexplained harness safety flag;
   - the clean-tree commit-SHA packaging path has not been run;
   - live verification is pending (operator scripts, smoke test, pipeline, experiments, Phase 5 gold evaluation, Phase 8 vectors).
3. **Required repair before any course pipeline execution.** `scripts/run-bounded-pipeline.sh:162-169`: a SUCCEEDED course execution whose run manifests are missing or unreadable must write a record (for example `result=manifests-missing`) before it exits. Owner: infra-engineer. Gate: code-reviewer.
4. **Budget requirement.** Before any course operation that is subject to the spend gate, a **CUSTOM** AWS budget must exist with all of these settings:
   - a gross-spend limit of at most **25 USD**;
   - a TimePeriod that starts on or before 2026-11-01 and ends after the last course operation;
   - no cost filters;
   - credits excluded (`IncludeCredit=false`) and refunds excluded (`IncludeRefund=false`).

   Its name is supplied as `SCHOLARCHAIN_BUDGET_NAME`. `sc_spend_gate` refuses any other configuration.
5. **Permission amendment.** The two read-only Docker inspection wildcards (`docker image inspect *`, `docker buildx imagetools inspect *`) are accepted in principle. The final amendment must first be checked to confirm that no unlisted sensitive sbt or Docker operation loses mandatory approval. It must use supported permission semantics, keep every hook and deny rule, and address JDK 17. It is returned for approval and is **not applied**.

Phase 14 is not started. No AWS operation is authorized by this record.
