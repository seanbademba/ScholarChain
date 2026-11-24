# Phase 4 repair-01: mandatory pre-EMR repairs M1-M3

Human authorization (2026-11-24): "Authorize only the focused M1–M3 pre-EMR repairs. LOW-CONSUMPTION MODE, Sonnet, one implementation agent and one reviewer. No AWS provisioning, deployment, push, Phase 5, or unrelated refactoring."

## Changes (hadoop-engineer; 6 files under modules/hadoop, +372/-59)

- **M1:** `Blocking.reduceStream` (Logic.scala) streams the values. It buffers at most cap+1 distinct members (cap-1 for ORCID), then only counts, and reports oversize with the true count (an upper bound if a mapper re-emits). Output within the cap is unchanged (sorted, deterministic). `BaseReducer.step` takes an Iterator (Tasks.scala).
- **M2:** `promote` runs planPromotion, then clearRunDirs (removes `_SUCCESS` and this job's `part-<tag>-*`), then movePromotion, then markSuccess (`_SUCCESS` written last). The scaladoc documents S3 rename as non-atomic copy plus delete, and that readers must require `_SUCCESS`.
- **M3:** per-reducer `StatsPart` lines go to `_stats/` (never promoted). `readStats` merges O(reducers) data. `computeStats` was removed, so the driver never reads the datasets. counters.json is unchanged.

## Tests and evidence

- New tests:
  - a 100,000-value one-pass block reports its exact size;
  - within the cap, shuffled and duplicated input gives identical emits;
  - a rerun with 3 then 1 reducers leaves no stale parts and `_SUCCESS` everywhere;
  - an interrupted promote leaves no `_SUCCESS`;
  - the exact bounded-run figures (702 works, 3,624 mentions, 702 teams, 11,488 pairs, 64,039 candidates: 450/2,013/61,576; max team 33 → 528; largest blocks 3/179/236; 0 rejects).
- `check` EXIT 0: core 256, tests 3, sparkTests 4, hadoop 56. `markTestRun: 319 tests passed`.
- Orchestrator: confirmed only the 6 files changed, read the check log, and confirmed by grep that no dataset reading is left in Pipeline.scala.

## Review: code-reviewer **APPROVE** (M1, M2, M3 resolved)

| Finding | Severity | Owner | When |
|---|---|---|---|
| R1 `rejects/_SUCCESS` is written after job 1, while jobs 2-3 append later. An interrupted run can leave a partial rejects directory marked complete. Readers should key completeness on the run manifest. | LOW | hadoop-engineer | document or fix before EMR |
| R2 `clearRunDirs` covers only directories in the current plan; old parts stay if a rerun writes nothing to a directory it wrote before. Unlikely with a fresh run token. | LOW | hadoop-engineer | before EMR |
| R3 DedupReducer still materializes its group. Keys are per record, so groups are small; watch reducer heap on the first EMR run. | INFO | hadoop-engineer / experiment-engineer | first EMR run |
| R4 `_stats` handling by the S3A committer is unverified. | INFO | infra-engineer / deploy-engineer | EMR smoke run |

Validated: LocalJobRunner on the local filesystem only. **UNVERIFIED:** EMR, YARN, HDFS and S3 behaviour.
