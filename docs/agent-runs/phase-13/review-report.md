# Phase 13 review report

## Round 1: code-reviewer, VERDICT: REQUEST_CHANGES

No HIGH findings. One MEDIUM and eight LOW findings, plus two INFO findings. All of them are owned by infra-engineer under `scripts/**`.

| # | Sev | Location | Finding |
|---|---|---|---|
| 1 | MEDIUM | `scripts/lib.sh:517-528` `sc_spend_gate` | Does not check budget `TimeUnit`, `CostFilters` or `IncludeRefund`, and treats a missing ActualSpend as $0. With a MONTHLY budget, spend resets on 1 December and the gate passes again, so cumulative gross spend could exceed $25 |
| 2 | LOW | `scripts/cleanup.sh:66` | `durable_re` omits `aws_cloudwatch_log_group`, so a quiesce or retire plan can delete the retained log groups without a data-loss acknowledgement |
| 3 | LOW | `scripts/cleanup.sh:129` | Archive-before-destroy accepts any old archive directory. It should be tied to the current revision or be newer than the latest record |
| 4 | LOW | `scripts/rollback.sh:64-66` | The rollback scope allows raising `desired_count` or deleting/replacing a service. That bypasses the activation authorization |
| 5 | LOW | `scripts/lib.sh:73` and `$(…)` callers | `refuse` inside a command substitution produces exit 70, not the documented 64 or 67. The matrix does not test this path |
| 6 | LOW | `archive-evidence.sh:76-77`, `cleanup.sh:184` | `plan_sha` and `plan_summary` are not initialized, so values inherited from the environment are archived as if verified |
| 7 | LOW | `run-experiment.sh:31,104` | The runner inherits the full environment, although the usage text claims otherwise. `maxRequests` and `maxConcurrency` are not enforced |
| 8 | LOW | `run-bounded-pipeline.sh:120-141` | A failure after `start-execution` writes no record, so a possibly billed execution has no provenance |
| 9 | LOW | `lib.sh:260-276` | Local isolation does not clear `-Daws.*` in `JAVA_TOOL_OPTIONS`, `SBT_OPTS` or `JAVA_OPTS`, which the SDK for Java v2 reads before environment variables |
| 10 | INFO | `deploy.sh:212`, `cleanup.sh:124` | The activation and confirm tokens can be derived from the plan SHA and revision. They add friction but are not a separate authorization. Document this |
| 11 | INFO | `package.sh:2` | The header says "Reproducible". Only the jars were shown to be reproducible |

Verified as holding:
- the environment parser, including value-swallowing orders;
- local/emulator isolation, apart from finding 9;
- decision 7 (no apply or destroy anywhere);
- the deploy staging, secrets-metadata-only and digest checks;
- create-only records with `set -C`, and tokens kept out of argv;
- persistent left untouched and refused;
- build: no push, allowlists, and a platform check before and after the build;
- DblpInputSuite split-boundary coverage preserved;
- ownership: no constitutional changes, and the validator reports 0 failures.

The marker at 2026-11-28T07:51:27Z (tests=498) is newer than every changed source.

## Round 2: code-reviewer re-review of the repairs, VERDICT: APPROVE

- Findings 1-11 are repaired. infra-engineer's report: the static-scope check script exited 0, env-matrix 320 passed and 0 failed (13 new cases, including 8 spend-gate budget fixtures), terraform test 3/0, `bash -n` clean.
- Spend gate: TimeUnit must be ANNUALLY or CUSTOM, the TimePeriod must start on or before 2026-11-01 and end after today, CostFilters must be empty, IncludeCredit and IncludeRefund must be false, and a missing spend value is refused.
- Deviation 2 (sound): quiesce accepts a data-loss acknowledgement only for log-group deletions, and the acknowledgement must match exactly. Every other durable type is still refused.
- Deviation 4 (sound): rollback may replace only `aws_ecs_task_definition`, because ECS task definitions are immutable. Services may only be updated, with desired_count not increased.
- Open (LOW, carried forward to Phase 14): `scripts/run-bounded-pipeline.sh:162-169`. A SUCCEEDED course execution whose run manifests are missing exits 70 and writes no record. Course pipeline runs are not authorized before Phase 14.
- INFO: an ANNUALLY budget resets on its anniversary, so a CUSTOM budget is recommended. A tool's own exit code in 64-70 or 75 passes through with no marker, but the script still fails closed.
- Test marker: `2026-11-28T07:51:27Z tests=498`. The later changes are script-only, and scripts are not test-gate source.

## Orchestrator note on the safety flag

The harness flagged infra-engineer's check and package step as a possible safety bypass. The agent's inventory lists two background Bash runs, `scripts/check.sh --env local` and `scripts/package.sh --env local --allow-dirty`, and reports no `dangerouslyDisableSandbox` and no environment override. The tree showed no constitutional or settings change. The likely trigger is the scripts' intended credential-variable clearing and the sbt and docker work running inside a script, but this is not verified, because the harness does not expose the flag's cause.
