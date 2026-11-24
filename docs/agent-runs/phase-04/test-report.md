# Phase 4 test report

The commands ran with Corretto 17 (`sbt -batch -no-colors -java-home <corretto17>`), from the repository root.

| Command | Exit | Key output |
|---|---|---|
| `hadoop/test` (iterations 1-2 failed: a test-compile clash and one wrong assertion; test fixes only) | 0 (final) | 51 hadoop tests |
| `fmt` | 0 | 7 files reformatted |
| `check` | **0** | `Passed: Total 256` (core), `3`, `4`, `51` (hadoop); checkModuleGraph OK; `counts: hadoop external spark=0 hadoop=2`; `markTestRun: 314 tests passed` |

Hadoop suites:

| Suite | Tests |
|---|---|
| DblpInputSuite (split boundaries) | 5 |
| DblpParseSuite (rejects) | 6 |
| PairSuite (0/1/3/6, 20, 22, 33 → 528) | 6 |
| EnrichmentSuite | 9 |
| BlockingSuite (including caps) | 9 |
| DedupSuite | 7 |
| PipelineSuite (end-to-end LocalJobRunner, rerun equivalence) | 9 |

Orchestrator independent check: the n(n-1)/2 sum over the 402 raw DBLP teams is 5,694, equal to the job's DBLP pairs.
