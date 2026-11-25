# Phase 9 local validation

All orchestrator sbt runs use Amazon Corretto 17 via `sbt -batch -no-colors -java-home /Library/Java/JavaVirtualMachines/amazon-corretto-17.jdk/Contents/Home`. The AWS fixture profile is explicitly unset.

Before the usage interruption, `storage/scalafmt`, `storage/Test/scalafmt`, and `storage/testOnly *RuntimeStorageSuite` ran in order and the process exited 0. **6 storage fixture tests passed, 0 failures, 0 errors.** The compiler reported one unused import in `RuntimeSnapshot.scala`. The scratch log is `/private/tmp/scholarchain-phase09-storage-focused.log`.

After resumption, rag-engineer ran `rag/scalafmt`, `rag/Test/scalafmt`, `rag/testOnly *CollaborationSuite`, and `rag/testOnly *CollaborationBenchmarkSuite` on Corretto 17. The process exited 0. **6 focused RAG tests and 5 benchmark tests passed**, with zero failures and errors. The scratch log is `/private/tmp/scholarchain-phase09-rag-focused.log`.

The pre-review bounded semantic integration passed one fixture test. The pre-review `sbt check` exited 0 with **466 passes and two opt-in skips**. It used the session-only `set Global / concurrentRestrictions += Tags.limit(Tags.Test, 1)` and `set hadoop / Test / parallelExecution := false` settings previously used for the existing Hadoop timeout. Scratch log: `/private/tmp/scholarchain-phase09-full.log`.

After the first review repairs, the focused RAG, benchmark, and bounded semantic suites passed 7, 7, and 1 tests. The orchestrator interrupted the subsequent full check (exit 130) when the reviewer identified a remaining bridge-ranking variant of the original scope defect. That interrupted run is not a full result. Scratch log: `/private/tmp/scholarchain-phase09-review-first-repair.log`.

## Final repaired tree

The orchestrator ran the following tasks with the same Corretto 17 invocation, keeping the opt-in AWS profile disabled:

```text
rag/scalafmt
rag/Test/scalafmt
rag/testOnly *CollaborationSuite
rag/testOnly *CollaborationBenchmarkSuite
rag/testOnly *SemanticBoundedIntegrationSuite
set Global / concurrentRestrictions += Tags.limit(Tags.Test, 1)
set hadoop / Test / parallelExecution := false
check
```

Focused RAG: **7 passed**. Benchmark query suite: **7 passed**. Bounded semantic integration: **1 passed**. These commands reported no failures or errors. The independent storage suite had already passed all six tests and is also included in `check`. Scratch log: `/private/tmp/scholarchain-phase09-final.log`.

- Final `sbt check`: exit 0, **469 passed**, 0 failures, 0 errors, and two opt-in skips. The 59 existing Hadoop tests passed. The dependency ledger, module graph and formatting checks passed, and `markTestRun` wrote the fresh marker. The orchestrator also ran the repository's stop-hook freshness check successfully.
- All service integrations in these runs were fixtures or SDK stubs. No live Neptune, Bedrock or S3 Vectors measurements were made.
