# Phase 10 local tests

Orchestrator sbt invocations used Amazon Corretto 17 via `sbt -batch -no-colors -java-home /Library/Java/JavaVirtualMachines/amazon-corretto-17.jdk/Contents/Home`, with `SCHOLARCHAIN_STORAGE_AWS_PROFILE` unset. No live AWS operation was run.

## Initial attempt

The orchestrator ran `storage/scalafmt`, `storage/Test/scalafmt`, `services/scalafmt`, `services/Test/scalafmt`, then `storage/testOnly *ServiceStorageSuite`. The five storage SDK-stub tests passed with zero failures or errors. The following `services/testOnly *ServiceSuite` stopped in compilation at `Persistence.scala:37`, where uPickle could not find an `AnswerResponse` reader. The process exited 1. The service suites and assembly did not run in that attempt. Scratch output: `/private/tmp/scholarchain-phase10-focused.log`.

The service repair attempt ran `services/scalafmt`, `services/Test/scalafmt`, and `services/testOnly *ServiceSuite`. Production compilation succeeded. Test compilation failed at `ServiceSuite.scala:282` with missing `munit.EventuallyOptions`. The process exited 1 before tests or assembly. Scratch log: `/private/tmp/scholarchain-phase10-http.log`.

After the fixture-helper rename, `services/scalafmt`, `services/Test/scalafmt`, `services/testOnly *ServiceSuite`, and `services/testOnly *ServicesBoundedIntegrationSuite` exited 0 on the pre-review tree: **6 focused service tests and 2 bounded HTTP tests passed**, with no failures or errors. Scratch log: `/private/tmp/scholarchain-phase10-http-r2.log`.

For the additive explain dependency, `rag/scalafmt`, `rag/Test/scalafmt`, and `rag/testOnly *CollaborationSuite *CollaborationBenchmarkSuite` exited 0: **14 tests passed**, 7 in each suite, with no failures or errors. Existing assertions were extended to verify the actual stages on ambiguity, malformed synthesis, and semantic-only retrieval. Scratch log: `/private/tmp/scholarchain-phase10-audit-trace.log`.

## Review-repaired tree

`services/scalafmt`, `services/Test/scalafmt`, `services/testOnly *ServiceSuite`, `services/testOnly *ServicesBoundedIntegrationSuite`, and `services/assembly` exited 0 after the four P1 repairs. **8 focused service tests and 3 bounded HTTP tests passed**, with no failures or errors. The suite covers stalled-loopback request recovery, persistence timeouts, and per-query scores and stages in explain. Scratch log: `/private/tmp/scholarchain-phase10-repaired.log`.

Assembly output was `modules/services/target/scala-3.3.9/services-assembly-0.1.0-SNAPSHOT.jar`, SHA-256 `16a157f9f2c65254cc8cfa526e9c0a4abde4a081fdf5fcb25acf14a84a354ccd`. The orchestrator ran `python3 /private/tmp/scholarchain-phase10-jar-smoke.py modules/services/target/scala-3.3.9/services-assembly-0.1.0-SNAPSHOT.jar`. The smoke checked the manifest, started `query`, `jobs`, and `read` as three independent Corretto 17 JVMs with an explicit loopback fixture profile and a shared scratch state directory, waited for each readiness endpoint, submitted an authenticated async query, retrieved its verified job result and evidence, and opened its explain record. The smoke exited 0 and stopped its fixture processes. Scratch output: `/private/tmp/scholarchain-phase10-jar-smoke.log`.

The final `sbt check` exited 0 with **485 passes, 0 failures, 0 errors, and 2 opt-in skips**. The command used the same Corretto 17 invocation plus the session-only settings `set Global / concurrentRestrictions += Tags.limit(Tags.Test, 1)` and `set hadoop / Test / parallelExecution := false` before `check`, preserving the full test inventory. The 59 Hadoop tests, build ledger, module graph, and format checks passed. `markTestRun` wrote a fresh marker for 485 tests. Scratch log: `/private/tmp/scholarchain-phase10-full.log`.
