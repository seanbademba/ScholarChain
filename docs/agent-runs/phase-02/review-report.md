# Phase 2 review report (code-reviewer, round 1)

Stored by the orchestrator from the code-reviewer agent's final message, 2026-11-24. The reviewer is read-only and did not run sbt; it read the logs listed in `test-report.md`.

**VERDICT: REQUEST_CHANGES.** No HIGH finding; two MEDIUM findings.

## MEDIUM

1. **The policy checks have never been shown to fail** (`project/BuildChecks.scala:50-135`, `build.sbt:225-237`). The only evidence is passing runs. checkModuleGraph prints internal edges only, so the logs cannot show that the Hadoop alignment rule had `hadoop:` entries to compare. By code reading it is not vacuous in principle, but that is inference. The same holds for the AWS-in-core, Spark-in-production and test-project-dependency rules. Closing options: (a) meta-build unit tests of the pure `BuildChecks` functions; (b) log per-project `spark:`/`hadoop:` counts and fail if hadoop, sparkAnalytics, tests or sparkTests have zero Hadoop entries; (c) a recorded negative run on a scratch copy of the build. Recommended: (b) plus (a). Owner: build-engineer.
2. **The skeleton does not survive a commit.** `modules/*` exist only as sbt `target/` output, with no `src/` directories. git does not track empty directories. `datasets/`, `infra/`, `scripts/`, `prompts/`, `experiments/`, `load-tests/`, `reports/` and the `tests/{contracts,end-to-end,adversarial}` directories are absent. Placeholders under another owner's path need that owner, or an orchestrator or human decision to defer. Owner: build-engineer, then each path's owner.

## LOW

3. `build.sbt:196-221`: `allProjects` and `root.aggregate` are two hand-maintained lists. A project missing from either one escapes markTestRun or checkModuleGraph. Derive both from one list. build-engineer.
4. `build.sbt:258-277`: markTestRun is sound: it runs once, fails on a test failure, fails on a non-Passed result, and fails on zero executed tests. Gap: `sbt markTestRun` alone writes the marker without the format, ledger or graph checks. build-engineer.
5. `project/Versions.scala:28-29`: scalafmt split the `spark` entry over two lines, against the ledger's one-line rule. It still works, because both regexes use `\s*`. build-engineer.
6. `project/BuildChecks.scala:143-190`: checkLedger does not scan build.sbt or plugins.sbt for inline versions. `jdkRelease = "17"` and the Dockerfile Java 17 tag are an unledgered mirror pair. The floating-value check is a rough substring test. build-engineer.
7. Hadoop DEBUG noise in test logs. `tests` depends on `services`, so logback (Runtime scope) is on the test classpath with no config. Fix: a `logback-test.xml` at WARN level (test-engineer) or exclude logback (build-engineer).
8. The smoke suites hardcode "3.5.8" and "3.4.2", which also live in the ledger. This is a hidden coupling with dependency-updater. test-engineer.
9. `.gitignore:2`: `target/` is unanchored and would ignore a source package named `target`, which docs/agents.md section 2 protects. build-engineer.

## INFO

10. The smoke tests are meaningful, not mocks: a real local[2] Spark session, a Scala 3 closure through an RDD, Row/StructType group-by, a real Hadoop 3.4.2 Configuration XML round trip and a local FileSystem round trip. Resources are cleaned up and flakiness risk is low. Phase 6 caveat: typed `Dataset[T]` encoders are not proven under Scala 3; use explicit Encoders or Rows.
11. Ownership and work-order compliance verified: every path is in its owner's territory, there is no application logic, the aliases exist, the Docker image is pinned by tag and full digest and runs as non-root with percentage memory limits, and the only documented environment variable is `SCHOLARCHAIN_IMAGE_TAG`.
12. Risks carried forward: A1 on EMR YARN is UNVERIFIED; dockerLocal and packageJobs were never run (services has no main class yet).

## Could not verify

Any sbt result directly; the exit code of check (no EXIT line in the logs; the orchestrator recorded it); Docker, packageJobs, EMR/YARN; whether the violation rules fire; who authored the test files. The marker's mtime (23:55:13) is later than every build and test source (`stat`, `find -newer`).

---

# Phase 2 review report (code-reviewer, round 2: focused re-review)

Stored by the orchestrator, 2026-11-24. **VERDICT: APPROVE.**

| Round 1 finding | Round 2 status |
|---|---|
| MEDIUM 1 (checks never shown to fail) | **Resolved.** Non-vacuity rule (`BuildChecks.scala:44-46, 120-124`) and per-project `counts:` logging (`build.sbt:220-228`). A negative scratch run with 3 injected faults gave exactly 4 violations and exit 1: the illegal edge hadoop -> storage, Hadoop 3.4.3 against the expected 3.3.4 in sparkAnalytics, and Spark plus Hadoop on storage. |
| MEDIUM 2 (empty module directories) | **Deferred by the human.** Real sources arrive in Phase 3+. |
| LOW 3 (two project lists) | **Resolved.** One `projectRefs` list (`build.sbt:197-212`) feeds both. |
| LOW 5 (ledger line split) | **Resolved.** Every entry is on one line, at most 100 columns, values unchanged. |
| LOW 9 (unanchored `target/`) | **Resolved.** `.gitignore:2-7` is anchored. The orchestrator's `git check-ignore` ignores all six build-output paths and not `modules/core/src/main/scala/target/X.scala`. |
| LOW 4, 6, 7, 8 | Carried forward (not in scope). |

INFO:
- The non-vacuity rule itself has no negative test. That is acceptable today: the counts are non-zero (hadoop=2 in hadoop, sparkAnalytics, tests and sparkTests; spark=12 in sparkAnalytics and sparkTests).
- Non-vacuity checks `external` only, not `compileExternal`.

Could not verify: sbt results (the reviewer read the logs); which untracked files changed in round 2 (no tracked baseline; the orchestrator kept a scratch baseline, `baseline-r4`).
