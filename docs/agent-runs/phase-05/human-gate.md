# Phase 05 Human Gate

> Status: **PENDING HUMAN DECISION.** code-reviewer round 2 APPROVE, conditional on the human accepting silver labels as a documented interim deviation. The README Phase 5 gate item "gold labels are human-reviewed (at least 200 pairs)" is **NOT MET**.

## What was reviewed
- [ ] `modules/entity-resolution` (53 files), `agent-report.md`, `test-report.md` (orchestrator-run: ER 75, check 397, final ER run EXIT 0), `review-report.md` (round 1 REQUEST_CHANGES, round 2 APPROVE), `er-evaluation-final.md`.

## Decisions needed
1. **Gold labels:** label the 210-pair queue (`modules/entity-resolution/review-queue/er-review-queue-v1.csv`) and rerun the gold path with frozen weights, **or** accept the silver evaluation as a documented interim deviation (risk to the rubric's "gold set, metrics" item).
2. **Same-name policy:** the 28.1% same-name homonym FP rate (9/32) is a disclosed limitation. Tighten it now (policy-file change, new run ID), or carry it forward.
3. Accept the deferred items: E6 (work-resolution proxy only), E8/E9 documentation, E10 (cache not thread-safe), E11 (queue README sampling note), LLM-adjudicated metrics (need Bedrock and AWS approval).

## Accepted / rejected (human architect, 2026-11-24)
- **Accepted:** Phase 5 entity resolution as reviewed (round 2 APPROVE; orchestrator-run ER 75 tests, check 397, final ER run EXIT 0).
- **Accepted as a documented interim deviation:** the silver-label evaluation. **Human-reviewed gold labels (at least 200 pairs) remain an UNMET rubric requirement.** The 210-pair queue is ready for labeling.
- **Same-name policy kept unchanged.** Documented limitation: 28.1% false-positive rate on same-name homonym negatives (9/32, ORCID hidden). The ORCID conflict rule and the transitive guard still prevent two ORCIDs from sharing a cluster.
- **Low-priority limitations (entity-resolution-engineer):** E10 (`CachingAdjudicator` not thread-safe; single-threaded use only) and E11 (review-queue strata are selected from system output, so gold metrics on it are not an unbiased random sample).
- **Deferred:** E6 (work-resolution proxy only), E8/E9 documentation, LLM-adjudicated metrics (need Bedrock and AWS approval).
- **Rejected:** nothing.

## Manual changes
- None to source. The orchestrator stopped the repair agent before its fmt/check (human cost control) and ran the verification itself.

## Remaining risk
- No gold labels; homonym precision; in-memory scale; no LLM path; A1 and EMR unverified.
