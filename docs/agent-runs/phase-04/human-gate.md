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

## Manual changes
- None.

## Accepted commit hash
- _Recorded in `commit.txt` after authorization._
