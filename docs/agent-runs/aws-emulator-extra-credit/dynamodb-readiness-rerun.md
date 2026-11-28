# Experiment 2 rerun after adding the DynamoDB readiness gate

**Status: BLOCKED-ON.** The readiness gate stopped the suite before any ScholarChain HTTP request because the first `DescribeTable` call timed out. This is a different failure from the earlier first-write HTTP 502.

## Reproduction and execution

The experiment owner ran the independently approved suite-only command once at commit `f9cfc402a13a040ff297ebfa4cd525a88c0ba9ed`.

```bash
/opt/homebrew/bin/python3 -B experiments/aws-emulator/run.py --env emulator --mode suite
```

Run `c09cbca11251` started at 01:00:16 CST and cleanup ended at 01:00:25 CST on November 28, 2026. It reused AWS Emulator 1.0.665 ARM64, the offline container and loopback TLS relay, the existing sbt launch, and the unchanged network sandbox. HTTPS health and exact signed emulator STS passed. Invalid credentials were rejected before DynamoDB calls. [Frozen source review](dynamodb-readiness-review.md) · [Sanitized run evidence](../../../experiments/aws-emulator/results/c09cbca11251/)

## Observed results

| Stage | Observation |
| --- | --- |
| Schema creation | Six `CreateTable` responses reported `CREATING`. The create phase took 289 ms. |
| Readiness | The SDK sent its first `DescribeTable` for the state table over an existing loopback TLS connection. The log shows no response before the SDK raised `ApiCallTimeoutException`. The gate stopped after 2,023 ms and one describe call. All six table statuses and the `due` GSI status remained `UNOBSERVED` by the gate. The 10-second overall readiness deadline was never reached. |
| HTTP assertions | The application roles did not start. Initial job submission, replay, conflict, job completion, evidence after restart, and authorization rejection were never reached. No HTTP outcomes were recorded. |
| Test result | The focused sbt process exited 1 in 6.552 seconds. MUnit reported 0 passes, 1 failed, 0 errors. |
| Cleanup | The relay, container and generated credentials were verified removed. The relay recorded four connections and one transport error. The evidence does not establish whether the relay error, the emulator, or another part of the request path caused the timeout. |

The readiness gate failed closed on the first SDK timeout. A subsequent diagnostic would need separate authorization and would need to distinguish the missing `DescribeTable` response from transport behavior before changing the timeout policy. No second suite run was performed. The accepted Experiment 1 matrix was preserved. The prior full check remains historical evidence. A full run was unnecessary while the opt-in suite failed and the final review remained blocked. The report and seven-minute demo are still a checkpoint. [Accepted matrix](connectivity-rerun.md) · [Previous integration failure](integration-rerun.md)

## Independent result review

**BLOCKED-ON** for Experiment 2 completion. The reviewer confirmed exact run provenance, TLS and emulator STS, six successful create calls, one unanswered describe request, the deadline and unobserved resource statuses, absence of application execution, and verified cleanup. The reviewer checked the sanitized evidence for credential, signature and private path patterns and found no matches. The review leaves the describe timeout's cause unresolved. The reviewer did not execute a run.
