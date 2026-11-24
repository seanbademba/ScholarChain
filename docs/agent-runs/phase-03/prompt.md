# Phase 3 prompt record

## 1. Human instructions (2026-11-24)

- Phase 2 was committed (`d4e0806`; hashes recorded in `cb6f9a7`). Begin Phase 3.
- domain-engineer establishes the shared core contracts first. dataset-engineer works independently on datasets and source manifests.
- No downstream agent implements against unapproved contracts. Contract tests and a successful `sbt check` are required before integration.
- At most two agents at a time, each with clearly separate file ownership. Neither may modify shared build files, evidence files or another agent's outputs.
- AWS provisioning stays paused. $25 hard ceiling, and explicit approval for every billable action.
- Prioritize working, verifiable features over build-system polish. Keep the 20/20 tracker current.

## 2. Dispatch plan

| Step | Agent | Files | Runs alongside |
|---|---|---|---|
| 3a | build-engineer | `build.sbt` and `project/Versions.scala`: add `com.typesafe:config` 1.4.10 (HOCON) to `core` only | 3b |
| 3b | dataset-engineer | `datasets/**` only | 3a, then 3c |
| 3c | domain-engineer | `modules/core/**` only (after 3a passes `sbt check`) | 3b |
| 3d | code-reviewer | read-only | — |
| 3e | human | contract approval gate; no downstream agent starts before it | — |

Reason for 3a: the README requires a configuration loader using environment variables plus versioned HOCON or YAML. The build has no such library, and the ledger structure belongs to build-engineer. `com.typesafe:config` latest release is 1.4.10 (Maven Central `maven-metadata.xml`, 2026-11-24). It is a Java library with no Scala binary coupling.

The exact work orders are in the dispatch prompts; each agent's final report is stored in `agent-report.md`.

## 3. Human decisions after review round 1 (2026-11-24)

- Repair round approved: F1, F2, F3 (strict HTTP 206 plus Content-Range plus byte count, with mocked tests), F4 (reference.conf preserved, verified on the real packaged jar), F5, F7, F10, F8, F13.
- **ORCID:** do not commit the 100 named API records. Keep only the ORCID iDs, the scripts and provenance. Investigate the CC0 Public Data File only if a bounded extraction is feasible without risking the deadline.
- **DBLP:** keep the current bounded real sample, with no unbounded download. Add clearly labeled synthetic journal-article fixtures for tests, separate from real statistics.
- **Spark:** JSON Lines for interchange; Parquet for Spark analytics tables.
- Order: domain-engineer and dataset-engineer in parallel; then build-engineer (F4); then code-reviewer.
- No Phase 4, no commit and no AWS until the human approves the final Phase 3 gate.

## 4. Carried-forward findings (owner, phase)

| Finding | Owner | Phase |
|---|---|---|
| F6 GraphEdge endpoint validation; recomputable edgeId | domain-engineer | before Phase 6 |
| F9 runtime-record provenance interpretation | domain-engineer / documentation-engineer | Phase 9 / 17 |
| F11 profile-key typo detection; explicit environment for deployed roles | domain-engineer | before Phase 13 |
| F14 synthetic journal fixtures used in Hadoop parser tests | hadoop-engineer / test-engineer | Phase 4 |
| F15 golden files for the remaining 9 record types | domain-engineer | when first consumed |
| F17 ruby/xmllint/python3 prerequisites | documentation-engineer (docs/tool-versions.md); docs/agents.md section 10 via factory-engineer | Phase 17 |
| Phase 2 LOW 4, 6, 7, 8 | build-engineer / test-engineer | opportunistic |
