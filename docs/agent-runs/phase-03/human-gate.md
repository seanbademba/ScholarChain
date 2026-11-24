# Phase 03 Human Gate

> Status: **APPROVED BY THE HUMAN ARCHITECT on 2026-11-24**, based on the round 2 APPROVE verdict and the orchestrator's independent verification. The commit is pending the human's explicit authorization after review of the staged list.

## What was reviewed
- [x] Core contracts (`modules/core`): 25 records plus MatchCandidate, stable IDs, pairs, enums, config, validation, the DatasetContract registry (JSONL interchange plus Parquet analytics twins), and DeterminismContract.
- [x] Datasets (`datasets/`): manifest, linked bounded sample, scripts, schemas, synthetic fixtures, validator.
- [x] Build change: Typesafe Config 1.4.10 in core; reference.conf/application.conf concat in fat jars.
- [x] `test-report.md`, `review-report.md` (round 1 APPROVE with findings; round 2 APPROVE), `agent-report.md`.

## Human decisions recorded (`prompt.md` sections 1 and 3)
- ORCID: iDs only; no named records in the repository.
- DBLP: the bounded real sample is kept (conference-only, 93% SIGIR, disclosed), plus labeled synthetic journal fixtures.
- Spark: JSONL for interchange, Parquet for analytics tables.

## Accepted / rejected
- **Accepted as resolved:** F1, F2, F3, F4, F5, F7, F8, F10, F12, F13, F14, and the Parquet analytics changes.
- **Accepted as carried-forward requirements:**
  - **N1:** Phase 4/5 producers must use DeterminismContract and `MatchDecision.forRun`/`validateAgainst`; test-engineer must add a rerun-equivalence test (hadoop-engineer, entity-resolution-engineer, test-engineer; Phase 4/5).
  - **N2** (INFO, non-blocking): the work namespace accepts `_` (domain-engineer, optional).
  - **F6** GraphEdge endpoint validation and recomputable edgeId (domain-engineer, before Phase 6).
  - **F9** runtime-record provenance interpretation (domain-engineer / documentation-engineer, Phase 9/17).
  - **F11** profile-key typo detection and explicit environment for deployed roles (domain-engineer, before Phase 13).
  - **F15** golden files for the remaining record types (domain-engineer, when first consumed).
  - **F16** Typesafe Config in core only (no action).
  - **F17** ruby/xmllint/python3 prerequisites (documentation-engineer; docs/agents.md section 10 needs a factory amendment; Phase 17).
- **Rejected:** nothing.
- Contracts are frozen at this commit. A change needs a new human-approved repair.

## Manual changes
- None by the human or orchestrator to source, data or build files. Hand-patched data by an agent: `selection-report.json` (repair-01, disclosed).

## Remaining risk / carried forward
- F6, F9, F11, F15, F16, F17, N1, N2 (owners and phases in `prompt.md` section 4 and `review-report.md` round 2).
- The real-network `fetch_dblp.sh` path is tested only through the shim.
- A1 on EMR is still unverified.

## Accepted commit hash
- _Recorded in `commit.txt` after the human authorizes the commit._
