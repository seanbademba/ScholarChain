# Phase 2 prompt record

## 1. Human decision (2026-11-23, recorded verbatim in substance)

- Accept Check 5's limitations temporarily and proceed with Phase 2. Check 5 stays recorded as FAIL (`docs/agent-runs/phase-01/test-report.md` §C). The agent factory is not redesigned or modified now.
- Manual verification safeguards: the orchestrator independently inspects every subagent's changed files, git diff, test commands and actual test results. `STATUS: COMPLETE` is never treated as proof that tests passed. The test-run marker is never created or modified by hand. If tests cannot run, report BLOCKED-ON honestly.
- No deadline. Phases 2-5 proceed step by step, verified implementation over speed. Sonnet by default, one agent at a time. Phase 3 does not start until Phase 2 is verified and the human approves.

## 2. Environment observed by the orchestrator (read-only)

- macOS 27.2.1, arm64.
- JDKs: Corretto 17.0.21.1 (`/Library/Java/JavaVirtualMachines/amazon-corretto-17.jdk/Contents/Home`, installed by the human for this phase), Temurin 21.0.7, OpenJDK 23.0.2 (system default), Java 11 x2.
- sbt runner 2.1.1 (`/opt/homebrew/bin/sbt`, installed by the human). The sbt version itself is set by `project/build.properties`.
- Not installed: scala, coursier, scalafmt CLI, spark, hadoop, docker, uvx.
- Human choice: build and test on JDK 17 to match the EMR 7.x Java runtime.

## 3. Preservation baseline (before dispatch)

Uncommitted Phase 1 human edits, which must survive Phase 2 unchanged:

| File | sha256 |
|---|---|
| `docs/agent-runs/phase-01/human-gate.md` | `00707f58d825648d4199ba441dbdbd8a600758adcb36c156df3f5fd8b8be5bf2` |
| `docs/agent-runs/phase-01/test-report.md` | `b911428246b35b0df92013588d83f8aafe5555c9ed506fae80ab087676360464` |
| `git diff -- docs/agent-runs/phase-01` | `024f8da5fdcbe3302d674d25753769d75016d8d9c7bfc00dc7300cf69fe4cb80` |

Second human message (2026-11-23): use JDK 17 explicitly for all Phase 2 build commands; preserve the uncommitted Phase 1 check-result changes; check the actual sbt version and Scala/Spark compatibility before pinning; Phase 2 only.

## 4. Work order sent to build-engineer (Phase 2, step 1), model Sonnet

The README Phase 2 work order (README "Phase 2: create the build and repository skeleton"), plus the orchestrator constraints in the dispatch prompt: JDK 17 via explicit `JAVA_HOME` on every sbt command; verify versions against Maven Central metadata before pinning; Spark via Scala 2.13 artifacts (`for3Use2_13`) in Provided scope; a build-level module-graph check wired into `check`; no files outside build-engineer ownership; no hand-made test marker; exact command and exit-code reporting.

Outcome: the human asked to inspect the build before any sbt run, so the orchestrator stopped the agent mid-task. The agent had written the build files but not verified any version and not run sbt. No final report exists.

## 5. Read-only version verification (orchestrator, 2026-11-23)

Every pinned version exists on Maven Central. Findings that changed the plan:

- EMR 7.14.0 (newest 7.x, released 2026-09-08) ships Spark 3.5.8-amzn-0 on Scala 2.12.18, Hadoop 3.4.2-amzn-2, and Corretto 17 by default. Source: AWS EMR Release Guide, `emr-release-app-versions-7.x.html` and `emr-7140-release.html`, read 2026-11-23. A Scala 3 Spark job therefore cannot run on EMR's bundled Spark.
- Spark 3.5.x is built against Hadoop 3.3.4. Explicit Hadoop 3.4.3 entries in sparkAnalytics would replace it silently.
- Provided-scope libraries do not pass through `dependsOn`, so the `tests` project would not see Spark or Hadoop.
- The draft `markTestRun` writes the marker when zero tests run.
- The Docker Hub tag `eclipse-temurin:17.0.21.1_2-jre-jammy` exists, digest `sha256:0197d17ef5317724fda570ba2263b5e011fa32663339a880414fdb186884a611` (Docker Hub tags API, 2026-11-23).
- `spark-3.5.8-bin-hadoop3-scala2.13.tgz` exists on archive.apache.org (HTTP 200).

## 6. Human decision (2026-11-23)

- Decision A: **A1**. Keep Scala 3 and run a Spark 3.5.8 distribution built for Scala 2.13 (on EMR YARN; UNVERIFIED until Phases 12-14).
- The six build changes are approved: Scala 3.3.9 and sbt 1.13.1 kept; Hadoop 3.4.2 in the hadoop module; Spark 3.5.8 (2.13 builds) in sparkAnalytics with no explicit Hadoop entries; Spark and Hadoop in Test scope for `tests` with a narrowly scoped graph-check exception; `markTestRun` fails on zero executed tests; Docker base image pinned by its full digest.
- Constraints: only Phase 2 build and configuration files change. No edits to `modules/**`, `tests/**`, `docs/**` or the agent factory. No sbt, installs or builds. Report BLOCKED-ON and wait for approval before any sbt run.
- Phase 1 checksums re-verified before the edits (unchanged, see section 3). Build files copied to the session scratchpad (`baseline-r1`) so the diff can be shown.

## 7. Revision 2 (human-approved)

Cross-module tests are split into `tests` (Hadoop 3.4.2, no Spark) and `sparkTests` (`tests/spark`; Spark 3.5.8 with the Hadoop 3.3.4 that Spark brings). Evidence: the spark-parent_2.13 POMs give hadoop.version 3.3.4 for Spark 3.5.8, 3.4.1 for 4.0.0 and 3.4.2 for 4.1.4. The AWS SDK is allowed in test projects, and still forbidden in core. Hadoop version alignment is checked per project.

## 8. Build verification checkpoints (JDK 17, Corretto 17.0.21.1)

The four commands each ran as `JAVA_HOME=<corretto17> sbt -batch -no-colors -java-home <corretto17> <task>`, run by build-engineer. The orchestrator read the logs independently.

| Run | Command | Exit | Result |
|---|---|---|---|
| 1 | about | 1 | `project/BuildChecks.scala:155:41: ';' expected but string literal found` (`\"` inside `s"..."` is rejected by the Scala 2.12.21 meta-build). Commands 2-4 were not run. |
| 2 | (human-approved one-line fix: `\"$v\"` became `'$v'`) | - | - |
| 2 | about | 0 | sbt 1.13.1, Java 17.0.21.1, project Scala 3.3.9, meta-build Scala 2.12.21 |
| 2 | fmt | 0 | Cosmetic only: `build.sbt`, `project/BuildChecks.scala`, `project/Versions.scala` |
| 2 | Test/compile | 0 | No warnings or errors (70 s, includes dependency resolution) |
| 2 | check | 1 | The format checks, `checkLedger` and `checkModuleGraph` passed (graph matches decision 2). Expected failure: `markTestRun: zero tests executed; marker not written` |

After run 2: no `.claude/.last-test-run`. Phase 1 checksums unchanged. The only new paths are git-ignored `target/` outputs (`modules/*/target`, `tests/target`, `tests/spark/target`, `project/target`, `project/project`, `target`). Logs are in the session scratchpad `phase02-run1/` and `phase02-run2/`. This is a checkpoint, not Phase 2 completion: no tests exist yet.
