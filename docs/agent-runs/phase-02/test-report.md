# Phase 2 test report

Every command ran with Corretto 17.0.21.1, as `JAVA_HOME=/Library/Java/JavaVirtualMachines/amazon-corretto-17.jdk/Contents/Home sbt -batch -no-colors -java-home <same> <task>`. Exit codes were echoed by the running agent. The orchestrator read every log independently. Logs are in the session scratchpad (`phase02-run1/`, `phase02-run2/`, `phase02-run3/`), so they are not durable; the key lines are quoted here.

| Run | Agent | Task | Exit | Key output |
|---|---|---|---|---|
| 1 | build-engineer | about | 1 | `BuildChecks.scala:155:41: ';' expected but string literal found` (Scala 2.12 meta-build). Stopped. |
| 2 | build-engineer | about | 0 | `welcome to sbt 1.13.1 (Amazon.com Inc. Java 17.0.21.1)`, `built against Scala 3.3.9`, `build definitions are using Scala 2.12.21` |
| 2 | build-engineer | fmt | 0 | `Reformatted 2 Scala sources`, `Reformatted 1 Scala sources` |
| 2 | build-engineer | Test/compile | 0 | `[success] Total time: 70 s`, with no warnings |
| 2 | build-engineer | check | 1 (expected) | checkLedger and checkModuleGraph OK; `markTestRun: zero tests executed; marker not written`. No marker created. |
| 3 | test-engineer | sparkTests/test | 0 | `RUNTIME spark=3.5.8 scalaLibrary=2.13.18 java=17.0.21.1`; `Passed: Total 4, Failed 0, Errors 0, Passed 4` |
| 3 | test-engineer | tests/test | 0 | `HADOOP version=3.4.2`; `Passed: Total 3, Failed 0, Errors 0, Passed 3` |
| 3 | test-engineer | fmt | 0 | `Reformatted 1 Scala sources` (test file) |
| 3 | test-engineer | check | 0 | checkLedger OK; graph matches decision 2; `markTestRun: 7 tests passed, wrote .../.claude/.last-test-run` |

Marker after run 3: `2026-11-24T05:55:13.300320Z tests=7`, mtime 23:55:13. That is newer than every build and test source (latest 23:54:54).

## Tests (7)

- `tests/spark/integration/scholarchain/smoke/SparkLocalSessionSmokeSuite.scala` (sparkTests, 4 tests):
  - DataFrame sum over 1..100 equals 5050;
  - Scala 3 closure through an RDD map/reduce equals 385;
  - Row/StructType group-by;
  - runtime versions.
- `tests/integration/scholarchain/smoke/HadoopConfigurationRoundTripSuite.scala` (tests, 3 tests):
  - VersionInfo is 3.4.2;
  - Configuration XML round trip;
  - local FileSystem write and read.

These are toolchain smoke tests, not application tests. They prove Scala 3.3.9 + Spark 3.5.8 (Scala 2.13 library) + JDK 17 locally, and the Hadoop 3.4.2 client. They do not prove behaviour on EMR (A1, UNVERIFIED).

## Run 4 (after the review fixes F1-F5, build-engineer)

| Task | Exit | Key output |
|---|---|---|
| Negative: checkModuleGraph on a scratch copy with 3 injected faults | 1 (expected) | `hadoop depends on {core, storage} but the accepted graph says {core}`; `sparkAnalytics has hadoop:hadoop-client-api:3.4.3 but its Hadoop version must be 3.3.4`; `storage has Spark on its classpath`; `storage has Hadoop on its classpath`; `checkModuleGraph failed with 4 violation(s)` |
| fmt | 0 | |
| check | 0 | `counts:` lines non-zero where required; graph matches; `Passed: Total 3` and `Passed: Total 4`; `markTestRun: 7 tests passed` |

Marker: `2026-11-24T06:06:48.813798Z tests=7`, newer than every build and test source (the orchestrator and code-reviewer each checked with `stat` / `find -newer`).
