# Phase 11 verification

Local orchestrator commands use Amazon Corretto 17 (`sbt -batch -no-colors -java-home /Library/Java/JavaVirtualMachines/amazon-corretto-17.jdk/Contents/Home`) and explicitly unset `SCHOLARCHAIN_STORAGE_AWS_PROFILE`.

The baseline run `tests/Test/scalafmt` followed by `tests/testOnly *Phase11DataSuite *Phase11ApiSuite` exited 1: **3 passed, 1 failed, 0 errors**. The failing assertion proved LocalJobRunner published a two-record input as accepted despite `max-input-records=1`. This is an observed production defect. The original test was retained and routed to hadoop-engineer. Scratch log: `/private/tmp/scholarchain-phase11-initial.log`. Test-engineer then added two unrun fixture declarations for mixed-script confusables and direct Neptune 504 handling, for six total.

The scoped owner-repair run used module formatting followed by `entityResolution/testOnly *RepairSuite` and `rag/testOnly *CollaborationSuite`. The ER suite passed all **17 tests** with no failures. RAG test compilation then failed on a new test's `Validated` value passed to a `StorageResult` helper, so no RAG test executed in that attempt. Rag-engineer corrected the test helper before the resumed focused run. Scratch log: `/private/tmp/scholarchain-phase11-er-rag.log`.

## Repaired targeted tree

The orchestrator formatted the affected Hadoop, RAG-test, service and cross-module test paths. It then ran `hadoop/testOnly *DblpInputSuite *DedupSuite`, `rag/testOnly *CollaborationSuite`, `services/testOnly *ServicesBoundedIntegrationSuite`, and `tests/testOnly *Phase11DataSuite *Phase11ApiSuite`. The process exited 0. **14 Hadoop, 8 RAG, 4 bounded service and 6 cross-module tests passed**, with no failures or errors. The original over-cap test now passes. The affected ER suite had already passed all 17 tests. Scratch log: `/private/tmp/scholarchain-phase11-focused.log`.

## Full local gate

`check` exited 0 with **497 passed, 0 failed, 0 errors, and 2 opt-in skips**. It used the session-only settings `set Global / concurrentRestrictions += Tags.limit(Tags.Test, 1)` and `set hadoop / Test / parallelExecution := false`. All 62 Hadoop tests passed, including the raw input and reject accounting regressions. Formatting, ledger, module graph, and `markTestRun` passed. Scratch log: `/private/tmp/scholarchain-phase11-full.log`. No live AWS or emulator profile was run.
