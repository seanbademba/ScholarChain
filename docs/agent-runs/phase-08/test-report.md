# Phase 8 local validation

The orchestrator explicitly unset `SCHOLARCHAIN_STORAGE_AWS_PROFILE` and used Amazon Corretto 17. The command was:

```sh
sbt -batch -no-colors -java-home /Library/Java/JavaVirtualMachines/amazon-corretto-17.jdk/Contents/Home \
  'rag/scalafmt' 'rag/Test/scalafmt' \
  'storage/testOnly *EmbeddingBatchSuite' \
  'rag/testOnly *SemanticSuite' \
  'rag/testOnly *SemanticBoundedIntegrationSuite' check
```

Scratch log: `/private/tmp/scholarchain-phase08-local-gates.log`.

- Focused storage batch suite: 5 passed, 0 failed, 0 errors.
- Focused RAG semantic and Titan request-stub suite: 4 passed, 0 failed, 0 errors.
- Bounded RAG integration and known-neighbor retrieval: 1 passed, 0 failed, 0 errors. It used synthetic fixture coordinates and in-memory store implementations. SDK request contracts were exercised with local stubs.
- The first full check exited 1. An existing Hadoop split-boundary test in `DblpInputSuite` exceeded its 30-second timeout (30.718 seconds). Other Hadoop tests passed, for 58 passed and 1 failure in that module. The Hadoop pipeline suite passed. This was the pre-repair run and it did not write a new marker.

## Repaired tree

With the AWS fixture disabled, the orchestrator ran the same Corretto 17 sbt executable and the following tasks in order:

```text
storage/scalafmt
storage/Test/scalafmt
rag/scalafmt
rag/Test/scalafmt
storage/testOnly *EmbeddingBatchSuite
rag/testOnly *SemanticSuite
rag/testOnly *SemanticBoundedIntegrationSuite
set Global / concurrentRestrictions += Tags.limit(Tags.Test, 1)
set hadoop / Test / parallelExecution := false
check
```

The two `set` commands are session-only settings for the retry after the Hadoop timeout. They preserve the full test inventory. Scratch log: `/private/tmp/scholarchain-phase08-final-gates.log`.

- Focused storage: 5 passed, 0 failures, 0 errors.
- Focused RAG: 6 passed, 0 failures, 0 errors.
- Bounded local ingestion and retrieval integration: 1 passed, 0 failures, 0 errors.
- Full `sbt check` on the repaired tree exited 0 with 449 passes, 0 failures, 0 errors, and two opt-in skips. The previously timed-out Hadoop suite passed all five tests and the split-boundary test passed within its existing timeout. The version ledger and module dependency checks passed, and `markTestRun` wrote a fresh marker after all modules passed.

All executions were local. The required live AWS ingestion and real-service measurements remain pending.
