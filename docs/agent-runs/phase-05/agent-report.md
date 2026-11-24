# Phase 5 agent report

Human authorization (2026-11-24): "Authorize Phase 5 — Entity Resolution only. LOW-CONSUMPTION MODE ... Enforce deterministic decidedAt from the persisted run manifest." The first attempt was blocked when an sbt prompt was denied, before any code was written. The human then authorized continuation, approved versioned adjudicator and prompt labels as module constants, and required the offline adjudicator to always abstain.

## entity-resolution-engineer: STATUS COMPLETE

- **43 files** in `modules/entity-resolution`:
  - main: Text, Adjudication, Policy, Resolver, Clustering, ErIo, EntityResolution, Evaluation, Main;
  - 5 test files;
  - a real-derived test fixture (`hadoop-fixture/`, 28 files, 352 KB, documented in FIXTURE.md).
- **Input:** the committed Hadoop PipelineTool, run once on the bounded sample (EXIT 0) into the scratchpad. It is read only through DatasetContract paths, with `_SUCCESS` required.
- **Full run:**
  - 64,039 candidates;
  - accepted 34,021 / rejected 14,732 / unresolved 14,166 / conflict 1,120;
  - 999 researchers (608 ORCID, 391 sc) and 3,624 authorships;
  - 58 ORCID-merge guard blocks;
  - 500 offline abstentions, 8,554 `llm_unavailable` (budget), 5,112 capped.
- **Evaluation (SILVER labels from ORCID, held out with ORCID hidden):** precision 0.997, recall 0.127, F1 0.225, abstention 0.779. Disclosed: one post-evaluation feature fix (`initialsCompatible`). The ≥200-pair human gold set is not met.
- **Determinism:** two nonces gave identical blanked sha256 for all 3 datasets.
- **Declared deviations:** weights, reliabilities and the adjudication budget are code defaults; confidence is an unfitted sigmoid; work resolution is DOI-only; everything is in memory.

## Orchestrator verification

- All 43 paths are under the module.
- The check log shows ER 58 and total 380, with entityResolution counts spark=0 hadoop=0.
- A grep of the ER main sources for http, bedrock, java.net and the wall clock found nothing.

## code-reviewer: REQUEST_CHANGES

See `review-report.md`.

No human or orchestrator edits to source.
