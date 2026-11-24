# Phase 3 review report (code-reviewer, round 1)

Stored by the orchestrator, 2026-11-24. Read-only review of modules/core (domain-engineer), datasets/** including repair-01 (dataset-engineer), and the build.sbt/Versions.scala config-library change (build-engineer).

**VERDICT: APPROVE.** No finding blocks the Phase 3 gate. MEDIUM F1-F3 must be resolved, or explicitly accepted by the human, before Phase 4. The contracts should not be called frozen until F1 is decided.

## Gate checklist

| Gate item | Result |
|---|---|
| Every record has provenance | PASS. All 18 batch/graph types validate Provenance. Runtime records (RunManifest, EvidenceBundle, QueryPlan, AnswerResponse) trace via run IDs, bundle, model ID and policy version (F9). |
| Wire-format contract tests pass | PASS. Ten golden files are checked in both directions, and the write side is byte-exact. |
| Manifest validation passes | PASS (orchestrator log). Strict checksum checking plus a 7-case self-test after repair-01. |
| Sample scripts do not silently fetch large files | PASS with gap F3 (64 MiB range, capped at 256; `--full --yes` required for a full download). |
| Pair ordering and time-window tests pass | PASS |
| No invented license, identifier or source | None found. Licences rest on the manifest's recorded URL and date; the reviewer cannot browse. |

## Findings

**MEDIUM**
- **F1** No `MatchCandidate` contract (`DatasetContract.scala`, `Records.scala`). Phase 4 job 5 emits MatchCandidate records and Phase 5 consumes them. `MatchDecision` needs a decision, so Hadoop cannot emit it. Add the record, a dataset entry, a golden file and a test before Phase 4. Phase 6 tables (components, communities, path evidence, summaries) can wait. Owner: domain-engineer.
- **F2** `MatchDecision.decidedAt` is a required wall-clock time (`Records.scala:371,395`), against the Phase 4 "equivalent logical output on rerun" gate. Use the run manifest's `createdAt`, or define logical equivalence with an explicit field exclusion list (decidedAt, provenance.runId). Owner: domain-engineer, then test-engineer.
- **F3** `fetch_dblp.sh:42-43`: `curl -r` has no `--fail`, no `--max-filesize` and no 206 check. A server ignoring Range would stream the 1.1 GB file, and an error body would be appended silently. Owner: dataset-engineer.

**LOW**
- **F4** `build.sbt:87-95`: assembly `MergeStrategy.first` applies to `reference.conf`. Add `concat`. It fails loudly (`config.missing`) if hit. Owner: build-engineer.
- **F5** `WorkRecord.validate` does not tie `workId` to source and sourceRecordId, does not require a non-blank `normalizedTitle`, and accepts a DOI with interior whitespace. Owner: domain-engineer.
- **F6** `GraphEdge` endpoints are not validated as node IDs, and `edgeId` cannot be recomputed from the record. Owner: domain-engineer.
- **F7** A lone UTF-16 surrogate becomes `?` in UTF-8, so two different IDs can hash equal. Reject it in `IdKinds`. Owner: domain-engineer.
- **F8** Manifest: DBLP Content-Length, Last-Modified and md5 come from a cache outside the repository; some README manifest fields are only partial; the SIGIR share should be stated (375/402); a stale comment mentions `not-found.txt`. Owner: dataset-engineer.
- **F9** Runtime records have no Provenance field. The gate interpretation is recorded above. Owner: domain-engineer or documentation.
- **F10** `SourceType` wire `semantic_scholar` vs manifest id `semantic-scholar`. Add a manifest-to-enum test, and the rule `provenance.sourceDataset == source.wire`. Owner: domain-engineer with dataset-engineer.
- **F11** Profile-file keys are not checked against reference.conf (typos are ignored); the `local` profile is used silently when the environment is unset. Owner: domain-engineer.

**INFO**
- F12 ORCID redistribution: human decision (keep with the disclosure, or commit the script and IDs only).
- F13 The `selection-report.json` hand patch is consistent with its hash but not disclosed in the repository.
- F14 There are no journal articles; Phase 4 needs synthetic `<article>` fixtures.
- F15 No golden files for 9 record types yet.
- F16 Typesafe Config is in core only.
- F17 The `ruby`, `xmllint` and `python3` prerequisites are not listed in docs/agents.md section 10.

## Open questions: reviewer recommendations
1. Mention-level pairs: keep.
2. Partition layout `source/snapshot/run`: accept.
3. clusterKey = smallest mention ID: accept for v1, and document cross-run stability.
4. Option encoding (explicit null on write, tolerant read): accept.
5. JSONL vs Parquet: keep JSONL for Hadoop and ER. The human decides for the Spark outputs before Phase 6.
6. decidedAt: see F2.
7. SourceType: see F10.
8. Year range constant: accept.
9. Fat-jar `reference.conf`: see F4.

## Round 2 (focused re-review of repair-02): **APPROVE**

| Finding | Status |
|---|---|
| F1 MatchCandidate | RESOLVED (`Records.scala:445-561`, `Enums.scala:36-40`, `Ids.scala:296-319`, registry entry, golden file) |
| F2 decidedAt / determinism | RESOLVED (`forRun`, `validateAgainst`; `DeterminismContract` covers all 17 batch types) |
| F3 DBLP range safety | RESOLVED. The shim test runs the real `fetch_dblp.sh`. Not covered: real curl `--max-filesize` on a 206. |
| F4 fat-jar reference.conf | RESOLVED (`build.sbt:90-91`) |
| F5, F7, F8, F10, F13 | RESOLVED |
| F12 ORCID | RESOLVED per the human decision: iDs only; records go to the cache outside the repository; the validator rejects named records |
| F14 journal articles | RESOLVED with labeled synthetic fixtures, excluded from statistics |
| Parquet analytics twins | RESOLVED |
| F6, F9, F11, F15, F16 | CARRIED FORWARD (see `prompt.md` section 4) |
| F17 | CARRIED FORWARD (needs a factory amendment) |

New findings:
- **N1 (LOW):** DeterminismContract and `forRun` are advisory. Phase 4/5 producers must use them, and test-engineer must add a rerun-equivalence test. Owners: hadoop-engineer, entity-resolution-engineer, test-engineer.
- **N2 (INFO):** the work namespace still accepts `_`, so `work:semantic_scholar:x` validates by shape. Optional fix, domain-engineer.

## Could not verify (round 1)
Live licence pages; the DBLP remote metadata; fat-jar behaviour; the orchestrator's Python, console and dataset numbers (not re-run by the reviewer); byte-for-byte sample regeneration; the Maven Central existence of config 1.4.10 (resolved by the orchestrator's sbt run).
