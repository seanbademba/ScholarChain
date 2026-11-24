# Phase 4 review report (code-reviewer)

**VERDICT: APPROVE.** No finding blocks the gate.

## Gate

| Gate item | Result |
|---|---|
| At least 2 real MapReduce jobs | MET (3, on LocalJobRunner) |
| DBLP record boundaries | MET (every cut point tested) |
| Pairs for 1, 2, 3 and large teams | MET |
| Counters and rejects visible | MET |
| Rerun equivalence | MET (N1 used correctly) |
| Provenance | MET |
| Adversarial cases | test-engineer's, still outstanding |

Work-order item 4 (blocking) is PARTIAL: 3 types only. That is adequate for the rubric; title and year work blocking is a gap for Phase 5. Item 3 (identifiers) is PARTIAL: only DOI and ORCID are used as exact keys.

## Findings

**MEDIUM (owner hadoop-engineer)**
- **M1** `Logic.scala:306-318, 431-438`, `Tasks.scala:146`: the reducer materializes every value of a key before applying the cap, so a hot name block on full DBLP could exhaust reducer memory on EMR. Use a mapper or combiner cap, or count-then-stream.
- **M2** `Pipeline.scala:307-323`: promote overwrites by file name only. A rerun with the same run ID and a different reducer count leaves stale part files. S3A rename is copy plus delete and not atomic. Clean the run directory before promoting, write `_SUCCESS` last, and document it.
- **M3** `Pipeline.scala:325-356`: computeStats reads every output line into the driver, which is not viable at scale. Use counters instead.

**LOW**
- `createdAt` defaults to the wall clock (`Pipeline.scala:102`).
- 3 blocking types; `max-input-records` not enforced.
- Blocking runs when no works are present (harmless).
- No multi-reducer rerun test and no multi-split full-job test.

**INFO**
- Phase 5 must take `decidedAt` from the persisted manifest (entity-resolution-engineer).
- The cross-module adversarial tests are outstanding (test-engineer).
- No EMR run yet (infra-engineer, Phases 12-15); it matters for the rubric's "EMR run" item.
- The version labels are not README-forbidden hardcoding.

## Could not verify

Builds and tests (relied on the orchestrator's logs), S3/EMR behaviour, reducer memory.
