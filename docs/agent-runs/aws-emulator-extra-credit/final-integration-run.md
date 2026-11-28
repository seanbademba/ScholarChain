# Passing ScholarChain emulator integration

Run `a4247ad4ca6f` used reviewed source commit `a9811a3b905455d016c4e29ee8bf2d046faf528a` in the isolated bonus branch. The experiment owner ran the suite only. Run time was approximately ten seconds from 01:12:51 to 01:13:01 CST on November 28, 2026 at the precision of the recorded timestamps.

```bash
/opt/homebrew/bin/python3 -B experiments/aws-emulator/run.py --env emulator --mode suite
```

The offline container, numeric loopback relay, host client sandbox, per-process PKCS12, and generated credentials were unchanged. CA-verified health returned `ok`, signed STS verified the exact emulator principal in account `000000000000`, and an invalid key was rejected before any fixture operation. The diagnostic mode and the accepted compatibility matrix were outside this execution. [Run metadata](../../../experiments/aws-emulator/results/a4247ad4ca6f/run.json) · [Identity](../../../experiments/aws-emulator/results/a4247ad4ca6f/sts.json)

The scope was actual ScholarChain `RunningRole`, `CollaborationWorkflow`, `AwsServiceStateStore` and `AwsOperationalStore` backed by emulator DynamoDB. The graph, snapshot and synthesis were fixtures. The suite used no semantic retrieval or live inference.

| Observed stage | Result |
| --- | --- |
| Creation | One service-state and five operational tables in 288 ms |
| Readiness | Six bounded describe calls. First active state table and active `due` GSI at 2,933 ms. All required resources active at 3,000 ms |
| Initial submission and same-key replay | HTTP 202, same job ID and Location, 25 ms replay |
| Key reuse with changed question | HTTP 409, 12 ms |
| One bounded job | HTTP 200, `SUCCEEDED`, nonempty claims, 348 ms |
| Fresh Read role and fresh client | Full evidence unchanged and HTTP 200, 142 ms |
| Request without a bearer | HTTP 401, 2 ms |

The one MUnit case passed in 4.269 seconds. The focused sbt process exited 0 in 8.340 seconds with one pass, zero failures and zero errors. The raw log was sanitized by the launcher and preserved without post-processing. SHA-256 `2fab0aa058322624f6d53ade14a6dedd7906eba25b548c51c82561217eeef8eb`. The credential, signature, token, cookie, bearer and private path scans found no sensitive matches. [Raw integration log](../../../experiments/aws-emulator/results/a4247ad4ca6f/integration.log)

Cleanup verified removal of the container, generated credentials and relay. The relay recorded seven connections and four unattributed transport errors. All application checks passed, and the observed evidence does not establish what caused those errors. [Cleanup](../../../experiments/aws-emulator/results/a4247ad4ca6f/cleanup.json) · [Relay counters](../../../experiments/aws-emulator/results/a4247ad4ca6f/relay.json)

The [written report](bonus-report.md) and [seven-minute recording script](report-and-demo.md) distinguish observed results, fixture boundaries and live AWS limits.

## Final standard check

After the opt-in run passed, the Scala change required a fresh marker for the independent completion gate. The standard check ran once on Corretto 17 with the emulator opt-in and AWS settings omitted.

```bash
bonus_jdk=$(/usr/libexec/java_home -v 17)
/usr/bin/env -i PATH="$bonus_jdk/bin:/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin" HOME="$HOME" JAVA_HOME="$bonus_jdk" \
  /opt/homebrew/bin/sbt -batch 'set Global / concurrentRestrictions += Tags.limit(Tags.Test, 1)' \
  'set hadoop / Test / parallelExecution := false' check
```

Exit 0. **497 passed, 3 opt-in skips, 0 failures and 0 errors.** The 268-second test phase finished at 01:17:54 CST on November 28, 2026. It passed formatting, version ledger and module graph checks and generated its own fresh marker. The emulator integration success is counted separately above.

```text
[info] checkLedger: no floating versions, mirrors agree
[info] checkModuleGraph: the project graph matches the accepted architecture
[info] Passed: Total 21, Failed 0, Errors 0, Passed 20, Skipped 1
[info] Passed: Total 4, Failed 0, Errors 0, Passed 4
[info] Passed: Total 12, Failed 0, Errors 0, Passed 12
[info] Passed: Total 76, Failed 0, Errors 0, Passed 76
[info] Passed: Total 37, Failed 0, Errors 0, Passed 36, Skipped 1
[info] Passed: Total 22, Failed 0, Errors 0, Passed 22
[info] Passed: Total 256, Failed 0, Errors 0, Passed 256
[info] Passed: Total 10, Failed 0, Errors 0, Passed 9, Skipped 1
[info] Passed: Total 62, Failed 0, Errors 0, Passed 62
[info] markTestRun: 497 tests passed, wrote <worktree>/.claude/.last-test-run
[success] Total time: 268 s (0:04:28.0), completed Nov 28, 2026, 1:17:54 AM
```

## Final independent review

**APPROVE · COMPLETE for the isolated local bonus scope.** The independent reviewer cross-checked the passing suite from the recorded commit, all five application checks, six active tables and index, exact local signed STS, security controls and cleanup. The reviewer independently verified that the maintained matrix has six passing rows and one Bedrock mismatch, with Neptune's data path limited to the primary emulator API. The fresh `tests=497` marker was newer than the reviewed Scala source. The reviewer checked the report and narration against the raw evidence and recorded no blocking findings. Graph, snapshot and synthesis fixture boundaries, four unattributed relay errors, and live AWS limitations remain explicit. The reviewer did not execute tests.
