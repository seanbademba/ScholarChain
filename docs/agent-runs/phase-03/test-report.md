# Phase 3 test report

All sbt commands ran with Corretto 17.0.21.1 (`sbt -batch -no-colors -java-home <corretto17>`). Logs are in the session scratchpad. The key lines are quoted here.

## Build and contract tests

| Who | Command | Exit | Key output |
|---|---|---|---|
| build-engineer | `check` (config library added) | 0 | `counts: core external spark=0 hadoop=0`; `markTestRun: 7 tests passed` |
| domain-engineer | `core/test`, 5 iterations (iteration 3: 12 failures, including a real enum-null bug, fixed) | 0 (final) | `Passed: Total 206, Failed 0` |
| domain-engineer | `fmt`, then `check` | 0 | `markTestRun: 213 tests passed` |
| **orchestrator** | `"core/test" check` (independent) | **0** | `Passed: Total 206` (core), 3, 4; checkLedger OK; `counts: core ... spark=0 hadoop=0`; checkModuleGraph OK; `markTestRun: 213 tests passed` |

Core suites: DatasetContract 43, StableId 30, Validation 29, Pair 26, SchemaVersion 25, Config 23, GoldenWire 19, Enum 11.

## Independent orchestrator checks

- **Stable IDs.** A Python re-implementation of the documented formula (`verify_ids.py`) reproduced the known answer `80a76b17…`, both golden mention IDs, and the golden coedge ID with the arguments in either order. The `(ab,c)` vs `(a,bc)` encodings differ, and UTF-8 order puts U+FF5E before U+1F600. Result: ALL OK.
- **Pairs (real Scala code, sbt console).** `Pairs.fromTeam`: n=20 gives `Right(190)` with 190 distinct; n=33 gives `Right(528)`; a duplicate gives `Left(List(pair.duplicate))`.
- **Config precedence (test `ConfigSuite.scala:69`).** `accept-threshold`: reference 0.92, file 0.80, system property 0.85, environment variable 0.90. Each higher level wins, and unset keys fall through.

## Dataset checks

| Check | Result |
|---|---|
| DBLP sample (own parser plus `xmllint --loaddtd`) | 402 inproceedings, well-formed; 871 distinct author strings; 4,401 name pairs; **1 connected component** |
| Large teams | 33 authors gives 528 = n(n-1)/2; 32 gives 496; 23 gives 253; a 20-author subset gives 190 |
| DOI joins | 402/402 DBLP records have a DOI. Crossref 150/150 and OpenAlex 150/150 matched to DBLP; all 150 appear in all three; OpenAlex titles agree with DBLP titles 150/150 |
| ORCID | 100 records, 100 valid checksums, 100 among the OpenAlex authors, 48 among the DBLP author ORCID attributes; no emails |
| Validator, real tree | exit 0 (50 PASS after repair-01) |
| Validator, negative, before repair-01 | missing file: exit 1. Well-formed wrong hash: exit 1. **Malformed checksum line: exit 0 (defect)** |
| Validator, after repair-01 | malformed line: **exit 1**. Self-test: 7/7 PASS |

## Repair-02

| Who | Check | Result |
|---|---|---|
| domain-engineer | `core/test`, then fmt, then check (1 failing iteration, test fixes only) | EXIT 0, core 256 tests, `markTestRun: 263 tests passed` |
| **orchestrator** | `check` (independent) | **EXIT 0**: core 256, 3, 4; `counts: core ... spark=0 hadoop=0`; `markTestRun: 263 tests passed` |
| orchestrator | golden files | The 10 original files are unchanged (mtime 00:36). New: `match-candidate.json` |
| **orchestrator** | `validate-manifest.sh` | exit 0, RESULT: PASS |
| **orchestrator** | `test-validate-manifest.sh` | 9/9 PASS (adds fixture tamper and named-ORCID reappearance) |
| **orchestrator** | `test-fetch-dblp.sh` (fake curl shim, real script) | 10/10 PASS: a 206 OK; 200 full body, wrong Content-Range, short body, 416 and 503 rejected (exit 3, nothing appended); Last-Modified changed rejected (exit 4); good resume equals the remote bytes |
| orchestrator | fixture `xmllint --valid` | exit 0 |
| orchestrator | ORCID | `samples/orcid` = `fetch-log.tsv` (2 columns) + `orcid-ids.txt` (100); never in git history |
| build-engineer | `hadoop/assembly`, `services/assembly`, then fmt, then check | EXIT 0; 263 tests |
| **orchestrator** | packaged jars | each jar has exactly 1 `reference.conf` with 3 `scholarchain` lines; jshell on the hadoop jar: `F4-CHECK er.policy-version=er-policy-v1 accept=0.92` |
