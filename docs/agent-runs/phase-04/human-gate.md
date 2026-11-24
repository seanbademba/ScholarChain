# Phase 04 Human Gate

> Status: **RATIFIED BY THE HUMAN ARCHITECT on 2026-11-24**, based on the code-reviewer APPROVE verdict and the reported test and LocalJobRunner evidence. The commit is pending separate explicit authorization.

## What was reviewed
- [x] `modules/hadoop` (17 files), `agent-report.md`, `test-report.md`, `review-report.md` (APPROVE).

## Accepted
- The completed **local** Hadoop implementation: 3 MapReduce jobs validated on LocalJobRunner over the real bounded sample; `check` EXIT 0, 314 tests.
- **Validated:** local Hadoop only. **UNVERIFIED:** EMR/YARN compatibility, S3 output semantics and cluster-scale memory. No EMR or YARN run has happened.

## Mandatory pre-EMR repairs (owner hadoop-engineer; must be done before the first EMR run)
- **M1:** bound reducer memory for large name blocks (cap before materializing values).
- **M2:** rerun safety against stale part files; no assumption that S3 rename is atomic (clean the run directory before promoting, write a success marker last, document it).
- **M3:** replace driver-side full-output collection with scalable statistics (counters or reducer-side aggregates).

## Carried forward (owner, phase)
| Finding | Owner | Phase |
|---|---|---|
| L1 `createdAt` defaults to the wall clock (deterministic default or documented `--created-at`) | hadoop-engineer | pre-EMR repair |
| L2 only 3 blocking types; no title/year/venue/affiliation work blocking | hadoop-engineer / entity-resolution-engineer | Phase 5 decision |
| L3 `max-input-records` not enforced | hadoop-engineer | pre-EMR repair |
| L4 blocking runs with no works (harmless) | hadoop-engineer | pre-EMR repair |
| L5 no multi-reducer rerun test and no multi-split full-job test | hadoop-engineer | pre-EMR repair |
| I1 `decidedAt` must come from the persisted run manifest | entity-resolution-engineer | Phase 5 |
| I2 cross-module adversarial tests (XML, Unicode, giant team, common name, duplicate IDs) | test-engineer | Phase 11, or earlier if capacity allows |
| I3 EMR run (rubric item "EMR run") | infra-engineer (script), deploy-engineer (run) | Phases 12-15 |
| I4 version labels as constants (accepted; not README-forbidden hardcoding) | — | — |

## Repair-01 (M1-M3): APPROVED BY THE HUMAN ARCHITECT (2026-11-24)
- Approved on the code-reviewer APPROVE verdict and the reported 319 passing tests (`check` EXIT 0). Details in `repair-01.md`.
- **M1, M2, M3: RESOLVED.**
- **Mandatory pre-EMR follow-ups (hadoop-engineer):**
  - R1: `rejects/_SUCCESS` written before jobs 2-3 append; key completeness on the run manifest, or fix.
  - R2: stale parts in directories absent from a rerun's plan.
  - Both go in the same pre-EMR pass as L1, L3, L4 and L5.
- INFO R3 (DedupReducer group materialization; watch heap on the first EMR run) and R4 (S3A committer handling of `_stats`) are carried to the EMR smoke run (infra-engineer / deploy-engineer).
- **Validated:** LocalJobRunner on the local filesystem only. **UNVERIFIED:** S3, EMR, YARN and HDFS behaviour.

## Repair-02 (R1, R2, R5, R6): RATIFIED BY THE HUMAN ARCHITECT (2026-11-24)
- Ratified on the code-reviewer APPROVE verdict and the reported 322 passing tests. **R1, R2, R5, R6: RESOLVED.**
- **Carried forward (optional, LOW; owner hadoop-engineer; next Hadoop change):**
  - R7: check the specific run-manifest directory, not the bare `manifests` root.
  - R8: derive `Produced` from the datasets the jobs declare.
- History: R1 and R2 were first accepted as functionally resolved; then the R5/R6 follow-up was authorized and completed.
- R5 (global hook removed) and R6 (cleanup guard test): code-reviewer APPROVE. `check` EXIT 0, 322 tests. Details in `repair-02.md`.
- Optional LOW notes R7 and R8 are recorded there (hadoop-engineer).
- Validated: local filesystem only. UNVERIFIED: S3A, HDFS and EMR.

## Manual changes
- None.

## Accepted commit hash
- _Recorded in `commit.txt` after authorization._
