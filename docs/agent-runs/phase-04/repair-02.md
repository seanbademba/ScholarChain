# Phase 4 repair-02: pre-EMR follow-ups R1 and R2

Human authorization (2026-11-24): "Authorize the focused R1/R2 pre-EMR Hadoop repairs only." LOW-CONSUMPTION mode; one implementation agent and one reviewer.

## Changes (hadoop-engineer; Pipeline.scala and PipelineSuite.scala, +158/-17)

- **R1:** `promoteParts` moves parts and writes no markers. Only after the last job succeeds does `markRunDirs` write every dataset `_SUCCESS` (including the shared rejects directory). Then `writeManifest` runs, then the run-level `_SUCCESS` in `run-manifests/run=<token>` is written last. A failure after any job leaves no marker. The scaladoc says readers must require the run-level marker.
- **R2:** before job 1, `clearStaleRun` deletes `part-*.jsonl` and `_SUCCESS` in every `<zone>/<ds>/v<N>/source=*/snapshot=*/run=<token>` directory of the 9 produced datasets (`runDirsOf`), plus the old run-level marker. It matches only exactly `run=<token>`.

## Tests and evidence

- New tests:
  - R1: an injected failure after `normalize` leaves no `_SUCCESS` outside `_staging`; a rerun succeeds; the markers equal runDirs + 1 exactly.
  - R2: planted stale run directories under extra sources and snapshots are removed; `run=run-other` is untouched; the rerun output equals run 1.
- `check` EXIT 0: core 256, tests 3, sparkTests 4, hadoop 58. `markTestRun: 321 tests passed`. The bounded figures are unchanged.
- Orchestrator: confirmed only the 2 files changed and read the check log.

## Review: code-reviewer **APPROVE** (R1, R2 resolved)

| Finding | Severity | Owner | When |
|---|---|---|---|
| R5 `afterJob` test hook is a `@volatile` global var in production code (`Pipeline.scala:337`). Driver-only, no-op by default, reset in `finally`, used only by PipelineSuite; it would race if suites ran Pipeline concurrently in one JVM. Prefer an optional hook parameter on `execute`. | LOW | hadoop-engineer | optional; before the rubric review (README deduction: "mutable shared state") |
| R6 the `Produced` dataset list (`Pipeline.scala:~340`) is hardcoded; a new dataset missing from it would escape stale-run cleanup. Add a guard test or comment. | INFO | hadoop-engineer | next hadoop change |

### Human decision (2026-11-24)
R1 and R2 are accepted as functionally resolved, but not ratified. A narrow follow-up for R5 and R6 was authorized.

### Follow-up: R5, R6 (hadoop-engineer; same 2 files)
- **R5:** the global `@volatile var afterJob` was removed. It is now a defaulted parameter `afterJob: String => Option[String] = _ => None` on `Pipeline.run` (`Pipeline.scala:93`), passed to `execute` (135, 175) and called after each promotion (~211). The R1 test passes it as an argument (`PipelineSuite.scala:354`). The orchestrator's grep finds no `@volatile` and no object- or class-level `var` in the hadoop main sources.
- **R6:** a new guard test (`PipelineSuite.scala:471-486`) asserts that every dataset written by the bounded run is in `Pipeline.Produced`, and that `Produced` is a subset of `DatasetContracts.all`. `Produced` (`Pipeline.scala:341`) carries a comment pointing to the test.
- `check` EXIT 0: core 256, tests 3, sparkTests 4, hadoop 59. `markTestRun: 322 tests passed`. The marker is newer than every hadoop source (orchestrator `find -newer`).
- **Review: code-reviewer APPROVE** (R5 and R6 resolved). New LOW notes, optional, owner hadoop-engineer:
  - **R7:** check the `manifests/run-manifests/.../run=<token>` directory rather than the bare `manifests` root (`PipelineSuite.scala:485`).
  - **R8:** derive `Produced` from the datasets the jobs declare, so rare-path outputs are covered too (`Pipeline.scala:341`).

By design: a crash between the dataset markers and the run-level marker leaves dataset markers without the run marker. Readers must require the run-level marker.

Validated: LocalJobRunner on the local filesystem only. **UNVERIFIED:** S3A, HDFS and EMR.
