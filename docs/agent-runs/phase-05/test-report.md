# Phase 5 test report

All commands ran with Corretto 17 (`sbt -batch -no-colors -java-home <corretto17>`). Logs are in the session scratchpad.

| Command | Exit | Key output |
|---|---|---|
| `hadoop/Test/runMain io.scholarchain.hadoop.PipelineTool ...` (bounded sample, nonce phase5-input, createdAt 2026-11-24T00:00:00Z) | 0 | real ER inputs |
| `entityResolution/test` (4 earlier iterations failed on test bugs only) | 0 | 58 tests |
| `fmt` | 0 | |
| Full ER runs a, b, c | 0 each | b and c: different nonces, identical blanked sha256 |
| `check` | **0** | `Passed: Total 256`, `3`, `58` (ER), `4`, `59`; `counts: entityResolution external spark=0 hadoop=0`; `markTestRun: 380 tests passed` |

ER suites: Text, Feature, Policy, Adjudication, Clustering, EntityResolution (end to end over the real-derived fixture), Evaluation.

## Repair round (E1-E9): verification run by the orchestrator, no agent

The repair agent was stopped by the orchestrator, under human cost control, before its own fmt/check. Every result below comes from the orchestrator's own runs.

| Command | Exit | Key output |
|---|---|---|
| `entityResolution/test` | **0** | `Passed: Total 75, Failed 0` |
| `check` | **0** | scalafmt checks pass; checkLedger OK; checkModuleGraph OK (`entityResolution ... spark=0 hadoop=0`); core 256, tests 3, ER 75, sparkTests 4, hadoop 59; `markTestRun: 397 tests passed` |
| `entityResolution/runMain io.scholarchain.er.Main` over the Phase 5 scratch Hadoop output (nonce phase5-final) | **0** | `run run:v1:01fb9c01… complete; 64039 decisions`; evaluation in `er-evaluation-final.md` (this directory) |

Orchestrator checks:
- **Policy literals:** the only numeric literals left in `Policy.scala` and `Resolver.scala` are 0.0, 1.0 and 2.0 (clamp, sigmoid, feature encoding, minimum block size).
- **Policy hash:** the policy sha256 is a run-manifest input (`EntityResolution.scala:93-94`, `InputSnapshot("er-policy", …)`).
- **Review queue:** the regenerated queue is byte-identical to `review-queue/er-review-queue-v1.csv`: 210 data rows, all with blank `human_label`, `reviewer` and `notes`. Strata: same-source 30, name variant 30, homonym-risk 30, cross-source 30, high-confidence abstention 25, work-to-work 24, held-out FN 20, held-out FP 11, backfill 9.
- **Evaluation headline (ORCID hidden):** false positives on same-name homonyms 9/32 = **28.1%**, name variants 2/1030 = 0.2%, all negatives 11/1062 = 1.0%. Sections cover leakage, the base rate, undefined precision, threshold sensitivity, per-path metrics, the work proxy (TP 416, FP 0, FN 34) and error analysis.
- **RepairSuite** has 15 tests, including the E1 end-to-end chain and the no-two-ORCIDs invariant over the fixture output.
