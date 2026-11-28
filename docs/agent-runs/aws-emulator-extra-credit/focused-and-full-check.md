# Focused and full repository verification

## Test-engineer focused verification

```bash
/usr/bin/env -u SCHOLARCHAIN_EMULATOR_RUN /opt/homebrew/bin/sbt -batch 'tests/testOnly *ScholarChainEmulatorSuite'
/usr/bin/env -u SCHOLARCHAIN_EMULATOR_RUN /opt/homebrew/bin/sbt -batch 'tests/Test/scalafmtOnly integration/io/scholarchain/services/ScholarChainEmulatorSuite.scala'
```

Both commands exited 0. The suite compiled and reported 0 passes, 1 expected opt-in skip, 0 failures and 0 errors. The initial formatter invocation using a wildcard exited 1 because scalafmt interpreted it as a literal path. The second command above formatted the exact file. The opt-in runtime was gated separately.

## Standard check

Amazon Corretto 17, clear inherited environment, emulator opt-in absent, bounded test concurrency from the accepted Phase 11 check.

```bash
jdk=$(/usr/libexec/java_home -v 17)
/usr/bin/env -i PATH="$jdk/bin:/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin" HOME="$HOME" JAVA_HOME="$jdk" \
  /opt/homebrew/bin/sbt -batch 'set Global / concurrentRestrictions += Tags.limit(Tags.Test, 1)' \
  'set hadoop / Test / parallelExecution := false' check
```

Exit 0. **497 passed, 3 opt-in skips, 0 failed, 0 errors.** The 16-case Hadoop `PipelineSuite` took 217.427 seconds. Diagnostics were attempted during the quiet interval, and the original process completed without a restart. Formatting, the version ledger and the module graph passed. The build's `markTestRun` task wrote its own fresh marker.

Sanitized output excerpt follows. Only the worktree path is replaced.

```text
[info] checkLedger: no floating versions, mirrors agree
[info] checkModuleGraph: the project graph matches the accepted architecture
[info] Passed: Total 21, Failed 0, Errors 0, Passed 20, Skipped 1
[info] Passed: Total 4, Failed 0, Errors 0, Passed 4
[info] Passed: Total 76, Failed 0, Errors 0, Passed 76
[info] Passed: Total 256, Failed 0, Errors 0, Passed 256
[info] Passed: Total 37, Failed 0, Errors 0, Passed 36, Skipped 1
[info] Passed: Total 12, Failed 0, Errors 0, Passed 12
[info] Passed: Total 10, Failed 0, Errors 0, Passed 9, Skipped 1
[info] Passed: Total 22, Failed 0, Errors 0, Passed 22
[info] Passed: Total 62, Failed 0, Errors 0, Passed 62
[info] markTestRun: 497 tests passed, wrote <worktree>/.claude/.last-test-run
[success] Total time: 251 s (0:04:11.0), completed Nov 27, 2026, 10:29:19 PM
```
